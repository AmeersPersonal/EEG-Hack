package backend.checkout;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * ============================================================================
 * @file: Checkout
 * @module: checkout
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Bilt Cart SDK client (staging only) and in-memory session status. The only code that reads
 *   the client secret. Never logs tokens.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Lets a member pay their restaurant check through Bilt's own checkout, in guest mode.
 * ============================================================================
 */
@Component
public class Checkout {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * ============================================================================
     * @function: Session
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Create response for the UI: sessionId, cst_ handoff token, expiry.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A ticket to open the payment screen, valid for about 30 minutes.
     * ============================================================================
     */
    public record Session(String sessionId, String token, String expiresAt) {
        /**
         * ====================================================================
         * @function: toString
         * @module: checkout
         * --------------------------------------------------------------------
         * [DEV SUMMARY]:
         *   Redacts the token so it cannot leak through logging.
         *
         * [CLIENT / PRODUCT SUMMARY]:
         *   Keeps the payment ticket private.
         * ====================================================================
         */
        @Override
        public String toString() {
            return "Session[" + sessionId + ", token=redacted]";
        }
    }

    /**
     * ============================================================================
     * @function: Status
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Last known status (OPEN, COMPLETED, CANCELLED, EXPIRED, REVERSED) and its event time.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Where the payment stands.
     * ============================================================================
     */
    public record Status(String sessionId, String status, Instant updatedAt) {
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final Map<String, Status> sessions = new LinkedHashMap<>();
    private final URI tokenUrl;
    private final URI apiUrl;
    private final String clientId;
    private final String clientSecret;
    private final String lookupUrl;
    private final String partnerUserId;

    private final Rewards rewards;
    private String accessToken;
    private Instant accessTokenExpiresAt;

    /**
     * ============================================================================
     * @function: Checkout
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Constructor injection. lookupUrl pins the single merchant check; callers cannot override it.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Payments can only go to the demo merchant.
     * ============================================================================
     */
    public Checkout(@Value("${bilt.checkout.token-url}") URI tokenUrl,
                    @Value("${bilt.checkout.api-url}") URI apiUrl,
                    @Value("${bilt.checkout.client-id:}") String clientId,
                    @Value("${bilt.checkout.client-secret:}") String clientSecret,
                    @Value("${bilt.checkout.lookup-url:}") String lookupUrl,
                    @Value("${bilt.checkout.partner-user-id}") String partnerUserId,
                    Rewards rewards) {
        requireStaging(tokenUrl);
        requireStaging(apiUrl);
        this.tokenUrl = tokenUrl;
        this.apiUrl = apiUrl;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.lookupUrl = lookupUrl;
        this.partnerUserId = partnerUserId;
        this.rewards = rewards;
    }

    /**
     * ============================================================================
     * @function: createSession
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /partner/cart/v1/checkout-sessions with a new Idempotency-Key per attempt, reused
     *   for up to 2 retries on 429/502/503/504.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Starts a payment without ever creating it twice.
     * ============================================================================
     */
    public Session createSession() {
        if (lookupUrl.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "BILT_CHECKOUT_LOOKUP_URL is not set.");
        }
        String body = JSON.writeValueAsString(
                Map.of("user", Map.of("partnerUserId", partnerUserId), "lookupUrl", lookupUrl));
        JsonNode json = post("/partner/cart/v1/checkout-sessions", body, UUID.randomUUID().toString());
        Session session = new Session(json.required("sessionId").asString(), json.required("token").asString(),
                json.required("expiresAt").asString());
        synchronized (sessions) {
            sessions.putIfAbsent(session.sessionId(), new Status(session.sessionId(), "OPEN", Instant.EPOCH));
        }
        return session;
    }

    /**
     * ============================================================================
     * @function: cancel
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Cancels a session this server knows. The final state still arrives by webhook.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Lets the member back out before paying.
     * ============================================================================
     */
    public Status cancel(String sessionId) {
        status(sessionId);
        post("/partner/cart/v1/checkout-sessions/" + URLEncoder.encode(sessionId, StandardCharsets.UTF_8) + "/cancel",
                "", null);
        apply(sessionId, "CANCELLED", Instant.EPOCH);
        return status(sessionId);
    }

    /**
     * ============================================================================
     * @function: status
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Local state from create/cancel/webhooks; no Bilt polling. 404 if unknown.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Has the payment gone through?
     * ============================================================================
     */
    public Status status(String sessionId) {
        synchronized (sessions) {
            Status status = sessions.get(sessionId);
            if (status == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown checkout session.");
            }
            return status;
        }
    }

    /**
     * ============================================================================
     * @function: apply
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Records a verified transition. Ignores older events; REVERSED is never overwritten and
     *   COMPLETED only moves to REVERSED. Accepted transitions settle the rewards ledger.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A late or repeated message can't undo a payment's real state.
     * ============================================================================
     */
    void apply(String sessionId, String status, Instant at) {
        synchronized (sessions) {
            Status current = sessions.get(sessionId);
            if (current != null && (at.isBefore(current.updatedAt())
                    || current.status().equals("REVERSED")
                    || (current.status().equals("COMPLETED") && !status.equals("REVERSED")))) {
                return;
            }
            sessions.put(sessionId, new Status(sessionId, status, at));
            rewards.settle(sessionId, status);
            if (sessions.size() > 1000) {
                sessions.remove(sessions.keySet().iterator().next());
            }
        }
    }

    /**
     * ============================================================================
     * @function: completeIfOpen
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Marks an OPEN session COMPLETED under the status lock. For simulation only.
     *   404 unknown session, 409 if not open.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Finishes a demo payment once; a cancelled one stays cancelled.
     * ============================================================================
     */
    Status completeIfOpen(String sessionId) {
        synchronized (sessions) {
            if (!status(sessionId).status().equals("OPEN")) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This checkout session is no longer open.");
            }
            apply(sessionId, "COMPLETED", Instant.now());
            return status(sessionId);
        }
    }

    /**
     * ============================================================================
     * @function: addItems
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Records the items of an OPEN session in the rewards ledger, under the status lock so a
     *   webhook cannot slip in between. 404 unknown session, 409 if no longer open.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Says what this payment is for, before it is paid.
     * ============================================================================
     */
    public Rewards.Purchase addItems(String sessionId, List<Rewards.Item> items,
                                     Map<Rewards.Partner, Long> redeemPoints) {
        synchronized (sessions) {
            if (!status(sessionId).status().equals("OPEN")) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This checkout session is no longer open.");
            }
            return rewards.record(sessionId, items, redeemPoints);
        }
    }

    /**
     * ============================================================================
     * @function: requireStaging
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Fails startup unless the host is a Bilt staging host or loopback (tests).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Guarantees no real money can move.
     * ============================================================================
     */
    private static void requireStaging(URI url) {
        String host = String.valueOf(url.getHost());
        boolean staging = host.equals("staging.biltrewards.com")
                || host.startsWith("staging.") && host.endsWith(".biltrewards.com");
        if (!staging && !host.equals("127.0.0.1") && !host.equals("localhost")) {
            throw new IllegalStateException("Checkout is restricted to Bilt staging, not " + host);
        }
    }

    /**
     * ============================================================================
     * @function: accessToken
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   client_credentials grant, cached until 1 minute before expiry.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Proves to Bilt that the request comes from our server.
     * ============================================================================
     */
    private synchronized String accessToken() {
        if (accessToken != null && Instant.now().isBefore(accessTokenExpiresAt)) {
            return accessToken;
        }
        if (clientId.isBlank() || clientSecret.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "BILT_CHECKOUT_CLIENT_ID and BILT_CHECKOUT_CLIENT_SECRET are not set.");
        }
        String form = "grant_type=client_credentials"
                + "&client_id=" + URLEncoder.encode(clientId, StandardCharsets.UTF_8)
                + "&client_secret=" + URLEncoder.encode(clientSecret, StandardCharsets.UTF_8)
                + "&scope=" + URLEncoder.encode("cart:sessions:read cart:sessions:write", StandardCharsets.UTF_8);
        HttpResponse<String> response = send(HttpRequest.newBuilder(tokenUrl)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)));
        if (response.statusCode() != 200) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Bilt rejected the checkout credentials (HTTP " + response.statusCode() + ").");
        }
        JsonNode json = JSON.readTree(response.body());
        accessToken = json.required("access_token").asString();
        accessTokenExpiresAt = Instant.now().plusSeconds(json.path("expires_in").asLong(900) - 60);
        return accessToken;
    }

    /**
     * ============================================================================
     * @function: post
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Authenticated partner-gateway POST with bounded retry. Passes through Bilt's error code.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One request to Bilt's payment service.
     * ============================================================================
     */
    private JsonNode post(String path, String body, String idempotencyKey) {
        for (int attempt = 0; ; attempt++) {
            HttpRequest.Builder request = HttpRequest.newBuilder(apiUrl.resolve(path))
                    .header("Authorization", "Bearer " + accessToken())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body));
            if (idempotencyKey != null) {
                request.header("Idempotency-Key", idempotencyKey);
            }
            HttpResponse<String> response = send(request);
            int status = response.statusCode();
            if (status < 300) {
                return JSON.readTree(response.body());
            }
            boolean retryable = status == 429 || (status >= 502 && status <= 504);
            if (retryable && idempotencyKey != null && attempt < 2) {
                long seconds = response.headers().firstValueAsLong("Retry-After").orElse(1L << attempt);
                sleep(Math.min(seconds, 5));
                continue;
            }
            String code = "UNKNOWN";
            try {
                code = JSON.readTree(response.body()).path("error").path("code").asString(code);
            } catch (JacksonException ignored) {
                // non-JSON error body from the gateway
            }
            HttpStatus mapped = switch (status) {
                case 404 -> HttpStatus.NOT_FOUND;
                case 409 -> HttpStatus.CONFLICT;
                case 429 -> HttpStatus.TOO_MANY_REQUESTS;
                default -> HttpStatus.BAD_GATEWAY;
            };
            throw new ResponseStatusException(mapped, "Bilt Checkout error " + status + " " + code);
        }
    }

    /**
     * ============================================================================
     * @function: send
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   HTTP send with a 20s timeout; transport failures become 502.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Network handling.
     * ============================================================================
     */
    private HttpResponse<String> send(HttpRequest.Builder request) {
        try {
            return http.send(request.timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not reach Bilt Checkout.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Interrupted.", e);
        }
    }

    /**
     * ============================================================================
     * @function: sleep
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Retry backoff in seconds.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Waits politely before trying again.
     * ============================================================================
     */
    private static void sleep(long seconds) {
        try {
            Thread.sleep(seconds * 1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Interrupted.", e);
        }
    }
}

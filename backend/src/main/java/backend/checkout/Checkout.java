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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 *   Bilt Checkout SDK client (staging only) and in-memory session status. The only code that reads
 *   the client secret. Never logs tokens.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Lets a member pay for their items on Bilt's own checkout page.
 * ============================================================================
 */
@Component
public class Checkout {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Logger log = LoggerFactory.getLogger(Checkout.class);
    private static final String SESSIONS_PATH = "/partner/checkout/v1/checkout-sessions";

    /**
     * ============================================================================
     * @function: Session
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Create response for the UI: sessionId, checkout page URL (carries the one-time launchCode
 *   in its fragment, valid about 5 minutes), session expiry.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The link that opens the payment screen. Open it right away.
     * ============================================================================
     */
    public record Session(String sessionId, String checkoutUrl, String expiresAt) {
        /**
         * ====================================================================
         * @function: toString
         * @module: checkout
         * --------------------------------------------------------------------
         * [DEV SUMMARY]:
         *   Redacts the checkout URL so the launch code cannot leak through logging.
         *
         * [CLIENT / PRODUCT SUMMARY]:
         *   Keeps the payment link private.
         * ====================================================================
         */
        @Override
        public String toString() {
            return "Session[" + sessionId + ", checkoutUrl=redacted]";
        }
    }

    /**
     * ============================================================================
     * @function: Status
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Last known status (OPEN, COMPLETED, CANCELLED, EXPIRED, FAILED, REVERSED) and its event time.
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
    private final URI pageUrl;
    private final String clientId;
    private final String clientSecret;
    private final String customerId;
    private final Map<String, Instant> lastRead = new ConcurrentHashMap<>();

    private final Rewards rewards;
    private String accessToken;
    private Instant accessTokenExpiresAt;

    /**
     * ============================================================================
     * @function: Checkout
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Constructor injection. Bilt derives the merchant from the client credentials. All three URLs
     *   must be staging.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Payments can only go to the demo merchant.
     * ============================================================================
     */
    public Checkout(@Value("${bilt.checkout.token-url}") URI tokenUrl,
                    @Value("${bilt.checkout.api-url}") URI apiUrl,
                    @Value("${bilt.checkout.page-url}") URI pageUrl,
                    @Value("${bilt.checkout.client-id:}") String clientId,
                    @Value("${bilt.checkout.client-secret:}") String clientSecret,
                    @Value("${bilt.checkout.customer-id}") String customerId,
                    Rewards rewards) {
        requireStaging(tokenUrl);
        requireStaging(apiUrl);
        requireStaging(pageUrl);
        this.tokenUrl = tokenUrl;
        this.apiUrl = apiUrl;
        this.pageUrl = pageUrl;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.customerId = customerId;
        this.rewards = rewards;
    }

    /**
     * ============================================================================
     * @function: createSession
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Validates the items and points, then POSTs /partner/checkout/v1/checkout-sessions with a new
     *   orderId and Idempotency-Key, both reused for up to 2 retries on 429/502/503/504. Line items
     *   carry full prices: redeemed points exist only in the local ledger. 400 bad items, 409 too few
     *   points.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Starts a payment for exactly these items, without ever creating it twice.
     * ============================================================================
     */
    public Session createSession(List<Rewards.Item> items, Map<Rewards.Partner, Long> redeemPoints) {
        rewards.quote(items, redeemPoints);
        List<Map<String, Object>> lines = new ArrayList<>();
        for (Rewards.Item item : items) {
            String title = item.description();
            if (title == null || title.isBlank() || title.length() > 100) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Each item needs a description of 1 to 100 characters.");
            }
            lines.add(Map.of("integratorSkuId", "item-" + (lines.size() + 1), "title", title,
                    "lineItemType", "PRODUCT", "quantity", 1, "unitPriceCents", item.amountCents(),
                    "amountCents", item.amountCents(), "currency", "USD"));
        }
        String body = JSON.writeValueAsString(Map.of("integratorCustomerId", customerId,
                "orderId", "order_" + UUID.randomUUID(), "lineItems", lines));
        JsonNode data = exchange(SESSIONS_PATH, body, UUID.randomUUID().toString()).required("data");
        String sessionId = data.required("sessionId").asString();
        String checkoutUrl = pageUrl.resolve(encode(sessionId)) + "#launchCode=" + data.required("launchCode").asString();
        Session session = new Session(sessionId, checkoutUrl, data.required("expiresAt").asString());
        synchronized (sessions) {
            sessions.putIfAbsent(sessionId, new Status(sessionId, "OPEN", Instant.EPOCH));
            rewards.record(sessionId, items, redeemPoints);
            rewards.settle(sessionId, sessions.get(sessionId).status());
        }
        return session;
    }

    /**
     * ============================================================================
     * @function: refresh
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Local status; while OPEN, reconciles with GET checkout-sessions/{id}, at most once per 5s per
     *   session. A failed read returns the local state. 404 if unknown.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Asks Bilt whether the payment has gone through, even without a webhook.
     * ============================================================================
     */
    public Status refresh(String sessionId) {
        Status local = status(sessionId);
        Instant now = Instant.now();
        Instant last = lastRead.get(sessionId);
        if (!local.status().equals("OPEN") || last != null && now.isBefore(last.plusSeconds(5))) {
            return local;
        }
        lastRead.put(sessionId, now);
        try {
            String remote = exchange(SESSIONS_PATH + "/" + encode(sessionId), null, null)
                    .required("data").required("status").asString();
            switch (remote) {
                case "COMPLETED", "CAPTURED" -> apply(sessionId, "COMPLETED", now);
                case "CANCELLED", "EXPIRED", "FAILED", "REVERSED" -> apply(sessionId, remote, now);
                default -> {
                    // still open
                }
            }
        } catch (ResponseStatusException | JacksonException e) {
            log.warn("Could not read checkout session {}: {}", sessionId, e.getMessage());
        }
        return status(sessionId);
    }

    /**
     * ============================================================================
     * @function: status
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Local state from create/reads/webhooks; no network. 404 if unknown.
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
                String oldest = sessions.keySet().iterator().next();
                sessions.remove(oldest);
                lastRead.remove(oldest);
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
     *   client_credentials grant without a scope (Bilt binds it to the client), cached until 1 minute
     *   before expiry.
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
        String form = "grant_type=client_credentials&client_id=" + encode(clientId)
                + "&client_secret=" + encode(clientSecret);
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
     * @function: exchange
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Authenticated partner-gateway call: POST with a body, GET when body is null. POSTs retry on
     *   429/502/503/504 with the same key. Passes through Bilt's error code.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One request to Bilt's payment service.
     * ============================================================================
     */
    private JsonNode exchange(String path, String body, String idempotencyKey) {
        for (int attempt = 0; ; attempt++) {
            HttpRequest.Builder request = HttpRequest.newBuilder(apiUrl.resolve(path))
                    .header("Authorization", "Bearer " + accessToken());
            if (body != null) {
                request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
            }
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
     * @function: encode
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   URL-encodes one value as UTF-8.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Plumbing.
     * ============================================================================
     */
    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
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

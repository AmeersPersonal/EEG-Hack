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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
    private static final long HELD_WAIT_SECONDS = 3;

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
     *   Last known status (OPEN, COMPLETED, CANCELLED, EXPIRED, FAILED, REVERSED) and updatedAt: when
     *   the session was created while OPEN, then the time of the event or status read that changed it.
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
    private final Map<String, CompletableFuture<Void>> rechecks = new ConcurrentHashMap<>();
    private final ExecutorService recheckPool = Executors.newFixedThreadPool(8,
            Thread.ofPlatform().daemon().name("checkout-recheck-", 0).factory());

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
     *   carry full prices: redeemed points exist only in the local ledger. Stores the session as OPEN
     *   at the current time, unless a webhook already recorded it. 400 bad items, 409 too few points,
     *   502 unreadable reply (nothing is stored or recorded).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Starts a payment for exactly these items, without ever creating it twice.
     * ============================================================================
     */
    public Session createSession(List<Rewards.Item> items, Map<Rewards.Partner, Long> redeemPoints) {
        return createSession(items, redeemPoints, null);
    }

    /**
     * ============================================================================
     * @function: createSession (with earn)
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   As createSession, plus an optional Rewards.Earn checked before Bilt is called (400/404/409/
     *   503 from Rewards.checkEarn) and stored with the purchase, so points are credited only when
     *   the session reaches COMPLETED.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Pay for dinner at a partner and earn in the program you picked, once the payment goes through.
     * ============================================================================
     */
    public Session createSession(List<Rewards.Item> items, Map<Rewards.Partner, Long> redeemPoints,
                                 Rewards.Earn earn) {
        rewards.quote(items, redeemPoints);
        rewards.checkEarn(earn);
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
        JsonNode data = exchange(SESSIONS_PATH, body, UUID.randomUUID().toString()).path("data");
        String sessionId = text(data, "sessionId");
        String checkoutUrl = pageUrl.resolve(encode(sessionId)) + "#launchCode=" + text(data, "launchCode");
        Session session = new Session(sessionId, checkoutUrl, text(data, "expiresAt"));
        synchronized (sessions) {
            sessions.putIfAbsent(sessionId, new Status(sessionId, "OPEN", Instant.now()));
            rewards.record(sessionId, items, redeemPoints, earn);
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
            String remote = text(exchange(SESSIONS_PATH + "/" + encode(sessionId), null, null).path("data"),
                    "status");
            switch (remote) {
                case "COMPLETED", "CAPTURED" -> apply(sessionId, "COMPLETED", now);
                case "CANCELLED", "EXPIRED", "FAILED", "REVERSED" -> apply(sessionId, remote, now);
                default -> {
                    // still open
                }
            }
        } catch (ResponseStatusException e) {
            log.warn("Could not read checkout session {}: {}", sessionId, e.getMessage());
        }
        return status(sessionId);
    }

    /**
     * ============================================================================
     * @function: refreshHeld
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Runs refresh for every OPEN session holding redeemed points, up to 8 at a time, and waits
     *   at most 3s for all of them. Slower reads carry on and settle the ledger when they answer; a
     *   session with a read still in flight is not given a second one. Holds no lock while calling
     *   Rewards, refresh or waiting. Never throws for a failed read.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Gets your points back from payments you walked away from, without leaving you waiting.
     * ============================================================================
     */
    void refreshHeld() {
        List<CompletableFuture<Void>> reads = new ArrayList<>();
        for (String sessionId : rewards.heldSessions()) {
            CompletableFuture<Void> read = rechecks.computeIfAbsent(sessionId,
                    id -> CompletableFuture.runAsync(() -> refresh(id), recheckPool));
            read.whenComplete((done, error) -> rechecks.remove(sessionId, read));
            reads.add(read);
        }
        try {
            CompletableFuture.allOf(reads.toArray(CompletableFuture[]::new)).get(HELD_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            // slow Bilt: answer now, the reads finish in the background
        } catch (ExecutionException e) {
            log.warn("Could not re-check a held checkout session: {}", e.getCause().getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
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
     *   Records a verified transition. An OPEN session accepts it whatever its time: that time is our
     *   clock at creation, not an event, and Bilt's may be earlier. REVERSED (a full refund) is
     *   accepted over any other status whatever its time, since the stored time may be our clock, and
     *   is never overwritten. Otherwise a final status ignores older events, and COMPLETED only moves
     *   to REVERSED. Accepted transitions settle the rewards ledger.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A late or repeated message can't undo a payment's real state.
     * ============================================================================
     */
    void apply(String sessionId, String status, Instant at) {
        synchronized (sessions) {
            Status current = sessions.get(sessionId);
            if (current != null && !current.status().equals("OPEN") && (current.status().equals("REVERSED")
                    || (!status.equals("REVERSED")
                            && (at.isBefore(current.updatedAt()) || current.status().equals("COMPLETED"))))) {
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
     *   before expiry. 502 unreadable reply, nothing cached. The lock covers only the cached fields,
     *   never the request, so callers that find the token expired at once may each fetch one.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Proves to Bilt that the request comes from our server.
     * ============================================================================
     */
    private String accessToken() {
        synchronized (this) {
            if (accessToken != null && Instant.now().isBefore(accessTokenExpiresAt)) {
                return accessToken;
            }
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
        JsonNode json = parse(response.body());
        String token = text(json, "access_token");
        synchronized (this) {
            accessToken = token;
            accessTokenExpiresAt = Instant.now().plusSeconds(json.path("expires_in").asLong(900) - 60);
        }
        return token;
    }

    /**
     * ============================================================================
     * @function: exchange
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Authenticated partner-gateway call: POST with a body, GET when body is null. POSTs retry on
     *   429/502/503/504 with the same key. Passes through Bilt's error code. A success reply that is
     *   not JSON is a 502.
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
                return parse(response.body());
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
     * @function: parse
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Reads a success reply as JSON; anything else is a 502. The parser's error is dropped on
     *   purpose: its message quotes the reply, which can hold a launch code or token.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A garbled answer becomes a clear error that gives nothing away.
     * ============================================================================
     */
    private static JsonNode parse(String body) {
        try {
            return JSON.readTree(body);
        } catch (JacksonException ignored) {
            throw unreadable();
        }
    }

    /**
     * ============================================================================
     * @function: text
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A field the reply must have, as text. Missing, null, blank, an object or an array is a 502.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   An incomplete answer is never treated as a payment.
     * ============================================================================
     */
    private static String text(JsonNode node, String field) {
        String value = node.path(field).asString("");
        if (value.isBlank()) {
            throw unreadable();
        }
        return value;
    }

    /**
     * ============================================================================
     * @function: unreadable
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   502 with a fixed reason and no cause, so no part of the reply reaches a response or a log.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Says the payment service answered with something we could not use.
     * ============================================================================
     */
    private static ResponseStatusException unreadable() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Bilt Checkout sent an unreadable reply.");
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

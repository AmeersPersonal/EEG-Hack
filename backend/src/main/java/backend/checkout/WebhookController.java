package backend.checkout;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * ============================================================================
 * @file: WebhookController
 * @module: checkout
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Receives Bilt Standard Webhooks signed with Ed25519 ("v1a"). Verifies raw bytes before
 *   parsing, rejects timestamps over 5 minutes off, and deduplicates on webhook-id.
 *   Other event types are acknowledged without being stored.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Bilt's trusted confirmation that a payment happened; forgeries are rejected.
 * ============================================================================
 */
@RestController
public class WebhookController {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final byte[] ED25519_X509_PREFIX = {
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00};

    private final Checkout checkout;
    private final List<PublicKey> keys = new ArrayList<>();
    private final Set<String> seen = new LinkedHashSet<>();

    /**
     * ============================================================================
     * @function: WebhookController
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Parses comma-separated whpk_ keys (two during rotation). A bad key fails startup.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Loads Bilt's signature key.
     * ============================================================================
     */
    WebhookController(Checkout checkout, @Value("${bilt.checkout.webhook-public-key:}") String publicKeys) {
        this.checkout = checkout;
        for (String key : publicKeys.split(",")) {
            if (!key.isBlank()) {
                keys.add(parseKey(key.trim()));
            }
        }
    }

    /**
     * ============================================================================
     * @function: receive
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /webhooks/bilt. 503 if no key (Bilt retries), 401 bad signature or stale,
     *   400 bad body, otherwise 204.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Updates the payment status when Bilt says so.
     * ============================================================================
     */
    @PostMapping("/webhooks/bilt")
    ResponseEntity<Void> receive(@RequestHeader("webhook-id") String id,
                                 @RequestHeader("webhook-timestamp") String timestamp,
                                 @RequestHeader("webhook-signature") String signatures,
                                 @RequestBody byte[] body) {
        if (keys.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Webhook key is not configured.");
        }
        if (body.length > 256 * 1024 || !fresh(timestamp) || !verified(id, timestamp, body, signatures)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid webhook.");
        }
        synchronized (seen) {
            if (!seen.contains(id)) {
                process(body);
                seen.add(id);
                if (seen.size() > 10_000) {
                    seen.remove(seen.iterator().next());
                }
            }
        }
        return ResponseEntity.noContent().build();
    }

    /**
     * ============================================================================
     * @function: simulatePayment
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /checkout/sessions/{id}/simulate-payment. Stand-in for the completed webhook while
     *   no key is configured. Loopback only (LocalOnlyFilter). 409 if a key is configured or
     *   the session is not OPEN, 404 if unknown.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Demo button: pretends the payment went through. Bilt has not confirmed it.
     * ============================================================================
     */
    @PostMapping("/checkout/sessions/{sessionId}/simulate-payment")
    Checkout.Status simulatePayment(@PathVariable String sessionId,
                                    @RequestHeader("X-Concierge") String marker) {
        if (!keys.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Simulation is off because a webhook key is configured.");
        }
        return checkout.completeIfOpen(sessionId);
    }

    /**
     * ============================================================================
     * @function: process
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Applies checkout.session.* events; a FULL refund means REVERSED. Ignores partial refunds,
     *   test deliveries and other types.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Records completed, cancelled, expired, failed or refunded payments.
     * ============================================================================
     */
    private void process(byte[] body) {
        try {
            JsonNode event = JSON.readTree(body);
            JsonNode data = event.path("data");
            if ("example".equals(data.path("id").asString(""))) {
                return;
            }
            String status = switch (event.path("type").asString("")) {
                case "checkout.session.completed" -> "COMPLETED";
                case "checkout.session.cancelled" -> "CANCELLED";
                case "checkout.session.expired" -> "EXPIRED";
                case "checkout.session.failed" -> "FAILED";
                case "checkout.session.refunded" ->
                        "FULL".equals(data.path("refund").path("scope").asString("")) ? "REVERSED" : null;
                default -> null;
            };
            if (status != null) {
                checkout.apply(data.required("sessionId").asString(), status,
                        Instant.parse(event.required("timestamp").asString()));
            }
        } catch (JacksonException | DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unreadable webhook body.", e);
        }
    }

    /**
     * ============================================================================
     * @function: fresh
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   True if the unix-seconds timestamp is within 300s of now.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Blocks replayed old messages.
     * ============================================================================
     */
    private static boolean fresh(String timestamp) {
        try {
            return Math.abs(Instant.now().getEpochSecond() - Long.parseLong(timestamp)) <= 300;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * ============================================================================
     * @function: verified
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   True if any v1a entry verifies "{id}.{timestamp}.{rawBody}" with any configured key.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Proves the message is really from Bilt.
     * ============================================================================
     */
    private boolean verified(String id, String timestamp, byte[] body, String signatures) {
        byte[] prefix = (id + "." + timestamp + ".").getBytes(StandardCharsets.UTF_8);
        for (String entry : signatures.split(" ")) {
            if (!entry.startsWith("v1a,")) {
                continue;
            }
            for (PublicKey key : keys) {
                try {
                    Signature verifier = Signature.getInstance("Ed25519");
                    verifier.initVerify(key);
                    verifier.update(prefix);
                    verifier.update(body);
                    if (verifier.verify(Base64.getDecoder().decode(entry.substring(4)))) {
                        return true;
                    }
                } catch (GeneralSecurityException | IllegalArgumentException e) {
                    // malformed entry: try the next one
                }
            }
        }
        return false;
    }

    /**
     * ============================================================================
     * @function: parseKey
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Turns "whpk_" + base64(32 raw bytes) into a JDK Ed25519 public key.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Reads Bilt's key.
     * ============================================================================
     */
    private static PublicKey parseKey(String whpk) {
        if (!whpk.startsWith("whpk_")) {
            throw new IllegalStateException("BILT_CHECKOUT_WEBHOOK_PUBLIC_KEY must start with whpk_");
        }
        byte[] raw = Base64.getDecoder().decode(whpk.substring(5));
        byte[] encoded = new byte[ED25519_X509_PREFIX.length + raw.length];
        System.arraycopy(ED25519_X509_PREFIX, 0, encoded, 0, ED25519_X509_PREFIX.length);
        System.arraycopy(raw, 0, encoded, ED25519_X509_PREFIX.length, raw.length);
        try {
            return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(encoded));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Invalid webhook public key", e);
        }
    }
}

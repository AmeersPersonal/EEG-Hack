package backend.checkout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * ============================================================================
 * @file: OpenSessionTimeTest
 * @module: checkout
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Unit test of the time on an OPEN session and of status ordering around it. Bilt is a loopback
 *   stub and webhooks are signed with a throwaway key. No real service is contacted.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that a waiting payment shows a real time, that Bilt's confirmation still counts when the
 *   two clocks disagree, and that late messages cannot undo a finished payment.
 * ============================================================================
 */
class OpenSessionTimeTest {

    private HttpServer stub;
    private volatile String remoteStatus = "OPEN";
    private KeyPair keys;
    private Rewards rewards;
    private Checkout checkout;
    private WebhookController webhooks;

    /**
     * ============================================================================
     * @function: start
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Starts a stub for the token, create (session cs_1) and read calls, and builds a Checkout and
     *   a WebhookController that point only at it.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend Bilt.
     * ============================================================================
     */
    @BeforeEach
    void start() throws IOException, GeneralSecurityException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            exchange.getRequestBody().readAllBytes();
            String body = path.equals("/token") ? "{\"access_token\":\"t\",\"expires_in\":900}"
                    : path.endsWith("/checkout-sessions")
                    ? "{\"data\":{\"sessionId\":\"cs_1\",\"launchCode\":\"lc\",\"expiresAt\":\"2030-01-01T00:00:00Z\"}}"
                    : "{\"data\":{\"status\":\"" + remoteStatus + "\"}}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        stub.start();
        URI url = URI.create("http://127.0.0.1:" + stub.getAddress().getPort() + "/");
        keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] encoded = keys.getPublic().getEncoded();
        String whpk = "whpk_" + Base64.getEncoder()
                .encodeToString(Arrays.copyOfRange(encoded, encoded.length - 32, encoded.length));
        rewards = new Rewards(1, 1, 1);
        checkout = new Checkout(url.resolve("token"), url, url.resolve("checkout/"), "test-client",
                "test-secret", "guest", rewards);
        webhooks = new WebhookController(checkout, whpk);
    }

    /**
     * ============================================================================
     * @function: stop
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Shuts the stub down.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Cleanup.
     * ============================================================================
     */
    @AfterEach
    void stop() {
        stub.stop(0);
    }

    /**
     * ============================================================================
     * @function: create
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Creates the stubbed session cs_1 with one $40 Bilt item.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Starts a payment for dinner.
     * ============================================================================
     */
    private void create() {
        checkout.createSession(List.of(new Rewards.Item(Rewards.Partner.BILT, "Dinner", 4000)), Map.of());
    }

    /**
     * ============================================================================
     * @function: deliver
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Passes a correctly signed checkout.session webhook with the given event time to the
     *   controller. The body always carries a full refund scope, which only refunded events read.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Pretends to be Bilt reporting on a payment.
     * ============================================================================
     */
    private void deliver(String messageId, String type, String sessionId, Instant at)
            throws GeneralSecurityException {
        byte[] body = ("{\"type\":\"checkout.session." + type + "\",\"timestamp\":\"" + at
                + "\",\"data\":{\"sessionId\":\"" + sessionId + "\",\"refund\":{\"scope\":\"FULL\"}}}")
                .getBytes(StandardCharsets.UTF_8);
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(keys.getPrivate());
        signer.update((messageId + "." + timestamp + ".").getBytes(StandardCharsets.UTF_8));
        signer.update(body);
        webhooks.receive(messageId, timestamp, "v1a," + Base64.getEncoder().encodeToString(signer.sign()), body);
    }

    /**
     * ============================================================================
     * @function: openSessionReportsARealTime
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   updatedAt of a new session lies between the instants around createSession, and a read that
     *   finds it still OPEN does not move it.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A waiting payment is not shown as last changed in 1970.
     * ============================================================================
     */
    @Test
    void openSessionReportsARealTime() {
        Instant before = Instant.now();
        create();
        Instant after = Instant.now();

        Checkout.Status open = checkout.refresh("cs_1");

        assertEquals("OPEN", open.status());
        assertTrue(!open.updatedAt().isBefore(before) && !open.updatedAt().isAfter(after),
                "updatedAt was " + open.updatedAt());
    }

    /**
     * ============================================================================
     * @function: webhookStampedBeforeOurClockStillCompletesAnOpenSession
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A signed completed event ten minutes older than the session's time applies, keeps the event
     *   time and settles the ledger.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A payment is still recorded when Bilt's clock is behind ours.
     * ============================================================================
     */
    @Test
    void webhookStampedBeforeOurClockStillCompletesAnOpenSession() throws GeneralSecurityException {
        create();
        Instant earlier = Instant.now().minusSeconds(600);

        deliver("msg_1", "completed", "cs_1", earlier);

        assertEquals(new Checkout.Status("cs_1", "COMPLETED", earlier), checkout.status("cs_1"));
        assertEquals(4000, rewards.accounts().get(Rewards.Partner.BILT).paidCents());
    }

    /**
     * ============================================================================
     * @function: statusReadCompletesAnOpenSession
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A read answering CAPTURED moves the OPEN session to COMPLETED.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Asking Bilt confirms the payment without a webhook.
     * ============================================================================
     */
    @Test
    void statusReadCompletesAnOpenSession() {
        create();
        remoteStatus = "CAPTURED";

        assertEquals("COMPLETED", checkout.refresh("cs_1").status());
        assertEquals(4000, rewards.accounts().get(Rewards.Partner.BILT).paidCents());
    }

    /**
     * ============================================================================
     * @function: refundStampedBeforeOurClockStillReversesACompletedSession
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A status read completes the session (stamped with our clock); a signed full refund stamped a
     *   minute earlier still reverses it and clears the ledger.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A refund is not lost when Bilt's clock is behind ours.
     * ============================================================================
     */
    @Test
    void refundStampedBeforeOurClockStillReversesACompletedSession() throws GeneralSecurityException {
        create();
        remoteStatus = "CAPTURED";
        checkout.refresh("cs_1");
        Instant earlier = Instant.now().minusSeconds(60);

        deliver("msg_1", "refunded", "cs_1", earlier);

        assertEquals(new Checkout.Status("cs_1", "REVERSED", earlier), checkout.status("cs_1"));
        assertEquals(0, rewards.accounts().get(Rewards.Partner.BILT).paidCents());
    }

    /**
     * ============================================================================
     * @function: finalStatusesKeepTheirOrderingRules
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   After a final status: older events are ignored, COMPLETED only moves to REVERSED, and
     *   REVERSED is never overwritten.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Late or repeated messages cannot undo a payment or a refund.
     * ============================================================================
     */
    @Test
    void finalStatusesKeepTheirOrderingRules() throws GeneralSecurityException {
        create();
        Instant at = Instant.now().minusSeconds(600);
        deliver("msg_1", "cancelled", "cs_1", at);
        deliver("msg_2", "completed", "cs_1", at.minusSeconds(1));
        assertEquals("CANCELLED", checkout.status("cs_1").status());

        deliver("msg_3", "completed", "cs_1", at.plusSeconds(1));
        deliver("msg_4", "expired", "cs_1", at.plusSeconds(2));
        assertEquals("COMPLETED", checkout.status("cs_1").status());

        checkout.apply("cs_1", "REVERSED", at.plusSeconds(3));
        deliver("msg_5", "completed", "cs_1", at.plusSeconds(4));
        assertEquals("REVERSED", checkout.status("cs_1").status());
        assertEquals(0, rewards.accounts().get(Rewards.Partner.BILT).paidCents());
    }

    /**
     * ============================================================================
     * @function: webhookAheadOfTheCreateResponseIsKept
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A webhook for a session not known yet is stored; createSession then keeps that status and
     *   time and settles the new purchase with it.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A very fast confirmation is not lost.
     * ============================================================================
     */
    @Test
    void webhookAheadOfTheCreateResponseIsKept() throws GeneralSecurityException {
        Instant at = Instant.now().minusSeconds(2);
        deliver("msg_1", "completed", "cs_1", at);

        create();

        assertEquals(new Checkout.Status("cs_1", "COMPLETED", at), checkout.status("cs_1"));
        assertEquals(4000, rewards.accounts().get(Rewards.Partner.BILT).paidCents());
    }
}

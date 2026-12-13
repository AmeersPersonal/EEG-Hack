package backend.checkout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

/**
 * ============================================================================
 * @file: UnreadableReplyTest
 * @module: checkout
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Replies from Bilt Checkout that cannot be used (not JSON, or a needed field missing) on the
 *   token, create and read calls. Bilt is a loopback stub; no real service is contacted. SECRET in
 *   a stubbed reply marks text that must never reach a response or the log.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that a garbled answer from the payment service gives a clear error, records no purchase
 *   and leaks nothing.
 * ============================================================================
 */
@ExtendWith(OutputCaptureExtension.class)
class UnreadableReplyTest {

    private static final String REASON = "Bilt Checkout sent an unreadable reply.";
    private static final String GOOD_TOKEN = "{\"access_token\":\"t\",\"expires_in\":900}";
    private static final String EXPIRY = "\"expiresAt\":\"2030-01-01T00:00:00Z\"";
    private static final List<String> NOT_JSON = List.of(
            "<html><body>SECRETpage</body></html>",
            "SECRETword",
            "{\"data\":{\"launchCode\":\"SECRETcut",
            "");

    private final AtomicInteger sessions = new AtomicInteger();
    private final AtomicInteger tokenCalls = new AtomicInteger();
    private volatile String tokenReply = GOOD_TOKEN;
    private volatile String createReply;
    private volatile String readReply;
    private HttpServer stub;
    private Rewards rewards;
    private Checkout checkout;
    private MockMvc mvc;

    /**
     * ============================================================================
     * @function: start
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Starts a stub for the token, create and read calls (200 text/html with whatever body the
     *   test set; a good create reply numbers its session) and builds a Checkout that points only at
     *   it, behind the real controller.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend Bilt.
     * ============================================================================
     */
    @BeforeEach
    void start() throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            exchange.getRequestBody().readAllBytes();
            String body;
            if (path.equals("/token")) {
                tokenCalls.incrementAndGet();
                body = tokenReply;
            } else if (path.endsWith("/checkout-sessions")) {
                body = createReply != null ? createReply : "{\"data\":{\"sessionId\":\"cs_"
                        + sessions.incrementAndGet() + "\",\"launchCode\":\"lc\"," + EXPIRY + "}}";
            } else {
                body = readReply;
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                exchange.getResponseBody().write(bytes);
            }
            exchange.close();
        });
        stub.start();
        URI url = URI.create("http://127.0.0.1:" + stub.getAddress().getPort() + "/");
        rewards = new Rewards(1, 1, 1);
        checkout = new Checkout(url.resolve("token"), url, url.resolve("checkout/"), "test-client",
                "test-secret", "guest", rewards);
        mvc = MockMvcBuilders.standaloneSetup(new CheckoutController(checkout, rewards)).build();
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
     *   POST /checkout/sessions with one $40 Bilt item.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Presses "pay" for dinner.
     * ============================================================================
     */
    private ResultActions create() throws Exception {
        return mvc.perform(post("/checkout/sessions").header("X-Concierge", "1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"items\":[{\"partner\":\"BILT\",\"description\":\"Dinner\",\"amountCents\":4000}]}"));
    }

    /**
     * ============================================================================
     * @function: assertUnreadable
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One create attempt must answer 502 with the fixed reason and nothing from the reply, and
     *   leave neither a session nor a purchase.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A clear error and no half-recorded payment.
     * ============================================================================
     */
    private void assertUnreadable(String reply) throws Exception {
        String response = create()
                .andExpect(status().isBadGateway())
                .andExpect(status().reason(REASON))
                .andReturn().getResponse().getContentAsString();
        assertFalse(response.contains("SECRET"), "echoed the reply: " + reply);
        for (String sessionId : List.of("cs_1", "")) {
            assertThrows(ResponseStatusException.class, () -> checkout.status(sessionId), reply);
            assertThrows(ResponseStatusException.class, () -> rewards.purchase(sessionId), reply);
        }
    }

    /**
     * ============================================================================
     * @function: unreadableCreateReplyIsA502AndRecordsNothing
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Non-JSON bodies, and JSON where data, sessionId, launchCode or expiresAt is missing, null,
     *   blank or not a single value.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   No payment link is made from a broken answer.
     * ============================================================================
     */
    @Test
    void unreadableCreateReplyIsA502AndRecordsNothing(CapturedOutput output) throws Exception {
        List<String> incomplete = List.of(
                "null",
                "[\"SECRETlist\"]",
                "{\"token\":\"SECRETother\"}",
                "{\"data\":null}",
                "{\"data\":{\"launchCode\":\"SECRETcode\"," + EXPIRY + "}}",
                "{\"data\":{\"sessionId\":\"cs_1\"," + EXPIRY + "}}",
                "{\"data\":{\"sessionId\":\"cs_1\",\"launchCode\":\"SECRETcode\"}}",
                "{\"data\":{\"sessionId\":\"cs_1\",\"launchCode\":null," + EXPIRY + "}}",
                "{\"data\":{\"sessionId\":\"\",\"launchCode\":\"SECRETcode\"," + EXPIRY + "}}",
                "{\"data\":{\"sessionId\":{\"v\":\"SECRETid\"},\"launchCode\":\"lc\"," + EXPIRY + "}}");

        for (List<String> replies : List.of(NOT_JSON, incomplete)) {
            for (String reply : replies) {
                createReply = reply;
                assertUnreadable(reply);
            }
        }

        assertEquals(0, rewards.accounts().get(Rewards.Partner.BILT).paidCents());
        assertFalse(output.getAll().contains("SECRET"), "a reply body reached the log");
    }

    /**
     * ============================================================================
     * @function: unreadableTokenReplyIsA502AndNothingIsCached
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Each bad token reply is a 502 and the next call asks for a token again; a good one then
     *   works.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One broken sign-in answer does not block later payments.
     * ============================================================================
     */
    @Test
    void unreadableTokenReplyIsA502AndNothingIsCached(CapturedOutput output) throws Exception {
        List<String> incomplete = List.of(
                "{}",
                "{\"token\":\"SECRETother\"}",
                "{\"access_token\":null}",
                "{\"access_token\":\"\"}",
                "{\"access_token\":{\"v\":\"SECRETtoken\"}}");
        int attempts = 0;
        for (List<String> replies : List.of(NOT_JSON, incomplete)) {
            for (String reply : replies) {
                tokenReply = reply;
                assertUnreadable(reply);
                assertEquals(++attempts, tokenCalls.get(), "a bad token was kept: " + reply);
            }
        }

        tokenReply = GOOD_TOKEN;
        create().andExpect(status().isOk());

        assertFalse(output.getAll().contains("SECRET"), "a reply body reached the log");
    }

    /**
     * ============================================================================
     * @function: unreadableStatusReadKeepsTheLocalState
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   refresh returns the stored OPEN state for every bad read reply, one new session per reply
     *   because reads are limited to one per 5s, and logs none of it.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A broken status answer shows the last known state instead of an error.
     * ============================================================================
     */
    @Test
    void unreadableStatusReadKeepsTheLocalState(CapturedOutput output) throws Exception {
        List<String> incomplete = List.of(
                "{}",
                "{\"data\":{\"token\":\"SECRETother\"}}",
                "{\"data\":{\"status\":null}}");
        for (List<String> replies : List.of(NOT_JSON, incomplete)) {
            for (String reply : replies) {
                create().andExpect(status().isOk());
                String sessionId = "cs_" + sessions.get();
                Checkout.Status before = checkout.status(sessionId);
                readReply = reply;

                assertEquals(before, checkout.refresh(sessionId), reply);
                assertEquals("OPEN", before.status());
            }
        }

        assertEquals(0, rewards.accounts().get(Rewards.Partner.BILT).paidCents());
        assertFalse(output.getAll().contains("SECRET"), "a reply body reached the log");
    }
}

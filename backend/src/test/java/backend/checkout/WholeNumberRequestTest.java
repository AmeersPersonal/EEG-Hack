package backend.checkout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * ============================================================================
 * @file: WholeNumberRequestTest
 * @module: checkout
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Full application test of the request JSON settings: a number with a decimal point sent for a
 *   whole-number field of POST /checkout/sessions is 400, not truncated. Bilt Checkout is a
 *   loopback stand-in; no real service is contacted.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Automated proof that nobody is charged an amount, or spends points, other than what was sent.
 * ============================================================================
 */
@SpringBootTest(properties = {"demo.data.enabled=false", "anthropic.api-key="})
@AutoConfigureMockMvc
class WholeNumberRequestTest {

    private static final HttpServer STUB;
    private static final List<String> SENT = new CopyOnWriteArrayList<>();
    private static final AtomicInteger SESSIONS = new AtomicInteger();

    static {
        try {
            STUB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            STUB.createContext("/", WholeNumberRequestTest::stub);
            STUB.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Autowired
    private MockMvc mvc;

    /**
     * ============================================================================
     * @function: properties
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Points every checkout URL at the stub and sets throwaway credentials.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Keeps tests away from real Bilt.
     * ============================================================================
     */
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        String url = "http://127.0.0.1:" + STUB.getAddress().getPort();
        registry.add("bilt.checkout.token-url", () -> url + "/token");
        registry.add("bilt.checkout.api-url", () -> url);
        registry.add("bilt.checkout.page-url", () -> url + "/checkout/");
        registry.add("bilt.checkout.client-id", () -> "test-client");
        registry.add("bilt.checkout.client-secret", () -> "test-secret");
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
    @AfterAll
    static void stop() {
        STUB.stop(0);
    }

    /**
     * ============================================================================
     * @function: fractionalAmountIsRejected
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   amountCents 1999.99, 1999.0 (a decimal point is enough) and the string "1999.99" are 400
     *   with no outside call.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A price with part of a cent is refused instead of being quietly rounded down.
     * ============================================================================
     */
    @Test
    void fractionalAmountIsRejected() throws Exception {
        int before = SENT.size();
        for (String amount : new String[] {"1999.99", "1999.0", "\"1999.99\""}) {
            create("{\"items\":[" + dinner(amount) + "]}").andExpect(status().isBadRequest());
        }
        assertEquals(before, SENT.size(), "Nothing may reach the payment service");
    }

    /**
     * ============================================================================
     * @function: fractionalPointsAreRejected
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   redeemPoints 0.9 is 400 with no outside call.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Part of a point is refused instead of being quietly dropped.
     * ============================================================================
     */
    @Test
    void fractionalPointsAreRejected() throws Exception {
        int before = SENT.size();
        create("{\"items\":[" + dinner("2000") + "],\"redeemPoints\":{\"BILT\":0.9}}")
                .andExpect(status().isBadRequest());
        assertEquals(before, SENT.size(), "Nothing may reach the payment service");
    }

    /**
     * ============================================================================
     * @function: wholeNumbersStillWork
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Whole amounts and points are accepted and sent to the stub unchanged.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Ordinary payments are unaffected.
     * ============================================================================
     */
    @Test
    void wholeNumbersStillWork() throws Exception {
        create("{\"items\":[" + dinner("1999") + "],\"redeemPoints\":{\"BILT\":0}}").andExpect(status().isOk());
        assertTrue(SENT.stream().anyMatch(s -> s.contains("\"unitPriceCents\":1999")));
    }

    /**
     * ============================================================================
     * @function: dinner
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One BILT item as JSON, with amountCents written exactly as given.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The sample purchase.
     * ============================================================================
     */
    private static String dinner(String amountCents) {
        return "{\"partner\":\"BILT\",\"description\":\"Dinner\",\"amountCents\":" + amountCents + "}";
    }

    /**
     * ============================================================================
     * @function: create
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /checkout/sessions as the UI does.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Presses "pay".
     * ============================================================================
     */
    private ResultActions create(String body) throws Exception {
        return mvc.perform(post("/checkout/sessions").header("X-Concierge", "1")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /**
     * ============================================================================
     * @function: stub
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Fake token and checkout-session responses with a new session id each time; records each
     *   request's path and body.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend Bilt.
     * ============================================================================
     */
    private static void stub(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        SENT.add(path + " " + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        String body = path.equals("/token")
                ? "{\"access_token\":\"t\",\"expires_in\":900}"
                : "{\"data\":{\"sessionId\":\"cs_" + SESSIONS.incrementAndGet() + "\",\"status\":\"OPEN\","
                        + "\"launchCode\":\"lc_abc\",\"expiresAt\":\"2030-01-01T00:00:00Z\"}}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}

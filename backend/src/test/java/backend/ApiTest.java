package backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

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
 * @file: ApiTest
 * @module: backend
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Full application test against a loopback stand-in for Bilt Checkout and the Gemini API.
 *   No real service is contacted.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Automated proof that chat, checkout and payment confirmation work end to end.
 * ============================================================================
 */
@SpringBootTest
@AutoConfigureMockMvc
class ApiTest {

    private static final HttpServer STUB;
    private static final KeyPair KEYS;
    private static final List<String> SEEN = new ArrayList<>();

    static {
        try {
            KEYS = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            STUB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            STUB.createContext("/", ApiTest::stub);
            STUB.start();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Autowired
    private MockMvc mvc;

    /**
     * ============================================================================
     * @function: properties
     * @module: backend
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Points every external URL at the stub and sets throwaway credentials.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Keeps tests away from real Bilt and AI services.
     * ============================================================================
     */
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        String url = "http://127.0.0.1:" + STUB.getAddress().getPort();
        byte[] encoded = KEYS.getPublic().getEncoded();
        String whpk = "whpk_" + Base64.getEncoder()
                .encodeToString(Arrays.copyOfRange(encoded, encoded.length - 32, encoded.length));
        registry.add("bilt.checkout.token-url", () -> url + "/token");
        registry.add("bilt.checkout.api-url", () -> url);
        registry.add("bilt.checkout.client-id", () -> "test-client");
        registry.add("bilt.checkout.client-secret", () -> "test-secret");
        registry.add("bilt.checkout.page-url", () -> url + "/checkout/");
        registry.add("bilt.checkout.webhook-public-key", () -> whpk);
        registry.add("demo.data.dir", ApiTest::seedCopy);
        registry.add("gemini.api-key", () -> "test-key");
        registry.add("gemini.base-url", () -> url);
    }

    /**
     * ============================================================================
     * @function: stop
     * @module: backend
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Shuts the stub down.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Cleanup.
     * ============================================================================
     */
    private static String seedCopy() {
        try {
            Path dir = Files.createTempDirectory("mock-data");
            for (String file : new String[] {"bilt_identity.sql", "lava_fans.json"}) {
                Files.copy(Path.of("..", "mock-data", file), dir.resolve(file));
            }
            return dir.toString();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void demoDataEndpoints() throws Exception {
        for (String url : new String[] {"/demo/members/BLT-1001/fan", "/demo/fans/LVA-2001",
                "/demo/fans/LVA-2001/points", "/demo/fans/LVA-2001/rewards", "/demo/teams/Miami Heat/offers",
                "/demo/fans/LVA-2001/exchange-preview?teamPoints=2000"}) {
            mvc.perform(get(url)).andExpect(status().isOk()).andExpect(jsonPath("$.data_notice").exists());
        }
        mvc.perform(get("/demo/fans/LVA-9999")).andExpect(status().isNotFound());
        String exchange = "{\"biltMemberId\":\"BLT-1004\",\"lavaFanId\":\"LVA-2004\",\"teamPoints\":1200}";
        demoPost("/demo/exchanges", exchange).andExpect(status().isConflict());
        demoPost("/demo/links",
                "{\"biltMemberId\":\"BLT-1004\",\"lavaFanId\":\"LVA-2004\",\"consentScope\":\"full\"}")
                .andExpect(status().isOk());
        demoPost("/demo/exchanges", exchange).andExpect(status().isOk())
                .andExpect(jsonPath("$.team_points_balance").value(1200));
        demoPost("/demo/fans/LVA-2004/checkins", "{\"venue\":\"Crypto.com Arena\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.bilt_rewards.eligible").value(true));
        demoPost("/demo/links", "{}").andExpect(status().isBadRequest());
        demoPost("/demo/exchanges", "{\"biltMemberId\":\"BLT-1004\",\"lavaFanId\":\"LVA-2004\"}")
                .andExpect(status().isBadRequest());
        mvc.perform(post("/demo/links").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    private ResultActions demoPost(String url, String body) throws Exception {
        return mvc.perform(post(url).header("X-Concierge", "1")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @AfterAll
    static void stop() {
        STUB.stop(0);
    }

    /**
     * ============================================================================
     * @function: stub
     * @module: backend
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Fake token, checkout-session and generateContent responses; records each request.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend Bilt and AI service.
     * ============================================================================
     */
    private static void stub(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        synchronized (SEEN) {
            SEEN.add(path + " " + exchange.getRequestHeaders().getFirst("Idempotency-Key") + " " + request);
        }
        String body;
        int code = 200;
        if (path.equals("/token")) {
            body = "{\"access_token\":\"t\",\"expires_in\":900}";
        } else if (path.equals("/partner/checkout/v1/checkout-sessions")) {
            body = "{\"data\":{\"sessionId\":\"cs_1\",\"status\":\"OPEN\",\"launchCode\":\"lc_abc\","
                    + "\"expiresAt\":\"2030-01-01T00:00:00Z\"}}";
        } else if (path.equals("/partner/checkout/v1/checkout-sessions/cs_1")) {
            body = "{\"data\":{\"sessionId\":\"cs_1\",\"status\":\"OPEN\"}}";
        } else if (path.startsWith("/v1beta/models/")) {
            body = """
                    {"candidates":[{"content":{"role":"model","parts":[{"text":"Try the jazz night."}]},
                     "finishReason":"STOP"}]}""";
        } else {
            code = 404;
            body = "{}";
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(code, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    /**
     * ============================================================================
     * @function: deliver
     * @module: backend
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Sends a webhook signed with the test key over signedBody, with actualBody as the payload.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Pretends to be Bilt confirming a payment.
     * ============================================================================
     */
    private ResultActions deliver(String id, String signedBody, String actualBody) throws Exception {
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(KEYS.getPrivate());
        signer.update((id + "." + timestamp + "." + signedBody).getBytes(StandardCharsets.UTF_8));
        return mvc.perform(post("/webhooks/bilt")
                .header("webhook-id", id)
                .header("webhook-timestamp", timestamp)
                .header("webhook-signature", "v1a," + Base64.getEncoder().encodeToString(signer.sign()))
                .contentType(MediaType.APPLICATION_JSON)
                .content(actualBody));
    }

    /**
     * ============================================================================
     * @function: checkoutThenWebhook
     * @module: backend
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Creates a session, rejects a tampered webhook, accepts a signed one, and ignores a late
     *   cancellation.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A payment can be started and only Bilt can mark it paid.
     * ============================================================================
     */
    @Test
    void checkoutThenWebhook() throws Exception {
        mvc.perform(post("/checkout/sessions").header("X-Concierge", "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"partner\":\"BILT\",\"description\":\"Dinner\",\"amountCents\":4000},"
                                + "{\"partner\":\"LAVA\",\"description\":\"Ticket\",\"amountCents\":2500}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checkoutUrl").value(org.hamcrest.Matchers.endsWith("/checkout/cs_1#launchCode=lc_abc")));
        synchronized (SEEN) {
            String sent = SEEN.stream().filter(s -> s.startsWith("/partner/")).findFirst().orElseThrow();
            assertEquals(false, sent.contains(" null "), "Idempotency-Key must be sent");
            assertEquals(true, sent.contains("\"integratorCustomerId\"") && sent.contains("\"title\":\"Dinner\""));
        }
        mvc.perform(get("/checkout/sessions/cs_1/rewards"))
                .andExpect(jsonPath("$.shares.LAVA.payableCents").value(2500));
        mvc.perform(get("/rewards")).andExpect(jsonPath("$.LAVA.paidCents").value(0));
        mvc.perform(post("/checkout/sessions/cs_1/simulate-payment").header("X-Concierge", "1"))
                .andExpect(status().isConflict());
        String completed = "{\"type\":\"checkout.session.completed\",\"timestamp\":\"2026-12-11T10:00:00Z\","
                + "\"data\":{\"sessionId\":\"cs_1\"}}";
        String cancelled = "{\"type\":\"checkout.session.cancelled\",\"timestamp\":\"2026-12-11T09:00:00Z\","
                + "\"data\":{\"sessionId\":\"cs_1\"}}";
        deliver("msg_a", completed, completed.replace("cs_1", "cs_2")).andExpect(status().isUnauthorized());
        mvc.perform(get("/checkout/sessions/cs_1")).andExpect(jsonPath("$.status").value("OPEN"));
        deliver("msg_a", completed, completed).andExpect(status().isNoContent());
        deliver("msg_b", cancelled, cancelled).andExpect(status().isNoContent());
        mvc.perform(get("/checkout/sessions/cs_1")).andExpect(jsonPath("$.status").value("COMPLETED"));
        mvc.perform(get("/rewards"))
                .andExpect(jsonPath("$.BILT.paidCents").value(4000))
                .andExpect(jsonPath("$.BILT.points").value(40))
                .andExpect(jsonPath("$.LAVA.paidCents").value(2500))
                .andExpect(jsonPath("$.LAVA.points").value(25));
    }

    /**
     * ============================================================================
     * @function: chatAnswersAndKeepsHistory
     * @module: backend
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Signed out: two turns in one conversation; the second request carries the first answer.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The concierge replies and remembers.
     * ============================================================================
     */
    @Test
    void chatAnswersAndKeepsHistory() throws Exception {
        String response = mvc.perform(post("/chat").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Any jazz this week?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reply").value("Try the jazz night."))
                .andReturn().getResponse().getContentAsString();
        String id = response.replaceAll(".*\"conversationId\":\"([^\"]+)\".*", "$1");
        mvc.perform(post("/chat").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":\"" + id + "\",\"message\":\"Thanks\"}"))
                .andExpect(status().isOk());
        synchronized (SEEN) {
            String last = SEEN.stream().filter(s -> s.startsWith("/v1beta/models/")).reduce((a, b) -> b).orElseThrow();
            assertEquals(true, last.contains("Try the jazz night.") && last.contains("SAMPLE DATA"));
        }
    }

    /**
     * ============================================================================
     * @function: outsidersAreBlocked
     * @module: backend
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A public Host gets 403 outside the webhook path; chat without a message is 400.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A public tunnel cannot use the member's session.
     * ============================================================================
     */
    @Test
    void outsidersAreBlocked() throws Exception {
        mvc.perform(get("http://tunnel.example.com/gaps")).andExpect(status().isForbidden());
        mvc.perform(get("/gaps")).andExpect(status().isOk());
        mvc.perform(post("/chat").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }
}

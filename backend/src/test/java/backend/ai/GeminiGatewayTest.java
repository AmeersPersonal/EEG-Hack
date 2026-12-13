package backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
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
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * ============================================================================
 * @file: GeminiGatewayTest
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Backup (Gemini) failure handling against a loopback stub: client status and wording, retry counts
 *   and what is logged. The real API is never called.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that an AI outage is explained correctly and leaves a safe trace for the team.
 * ============================================================================
 */
@ExtendWith(OutputCaptureExtension.class)
class GeminiGatewayTest {

    private static final String KEY = "test-secret-key";
    private final AtomicInteger requests = new AtomicInteger();
    private HttpServer stub;
    private String baseUrl;
    private volatile int code;
    private volatile String reply;

    /**
     * ============================================================================
     * @function: start
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Stub on an ephemeral loopback port answering with the current code and reply.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend AI service.
     * ============================================================================
     */
    @BeforeEach
    void start() throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(code, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        stub.start();
        baseUrl = "http://127.0.0.1:" + stub.getAddress().getPort();
    }

    /**
     * ============================================================================
     * @function: stop
     * @module: ai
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
     * @function: setupProblemsNameTheSetting
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Missing or refused key names GEMINI_API_KEY; unknown model names GEMINI_MODEL.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The message points at the setting that is actually wrong.
     * ============================================================================
     */
    @Test
    void setupProblemsNameTheSetting() {
        ResponseStatusException missing = call("");
        assertEquals(503, missing.getStatusCode().value());
        assertTrue(missing.getReason().contains("GEMINI_API_KEY is not set"), missing.getReason());
        assertEquals(0, requests.get());

        String invalid = """
                {"error":{"code":400,"message":"API key not valid.","status":"INVALID_ARGUMENT","details":[
                {"@type":"type.googleapis.com/google.rpc.ErrorInfo","reason":"API_KEY_INVALID"}]}}""";
        assertFailure(503, "Check GEMINI_API_KEY.", answer(400, invalid));
        assertFailure(503, "Check GEMINI_API_KEY.", answer(401, "{}"));
        assertFailure(503, "Check GEMINI_API_KEY.", answer(403, "{}"));
        assertFailure(503, "Check GEMINI_MODEL.", answer(404, "{}"));
    }

    /**
     * ============================================================================
     * @function: dailyQuotaIsExplainedAndNotRetried
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A PerDay quota violation is one request, a 429 and the wait from retryDelay.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The member is told the day's allowance is gone, not to retry shortly.
     * ============================================================================
     */
    @Test
    void dailyQuotaIsExplainedAndNotRetried() {
        ResponseStatusException spent = answer(429, quota("GenerateRequestsPerDayPerProjectPerModel-FreeTier",
                ",{\"@type\":\"type.googleapis.com/google.rpc.RetryInfo\",\"retryDelay\":\"50776s\"}"));
        assertFailure(429, "Today's AI quota is used up. Try again in about 14 hours.", spent);
        assertEquals(1, requests.get());

        assertFailure(429, "Today's AI quota is used up. Try again in about 2 minutes.",
                answer(429, quota("RequestsPerDay", ",{\"retryDelay\":\"90.5s\"}")));
        assertFailure(429, "used up. Try again tomorrow.", answer(429, quota("RequestsPerDay", "")));
    }

    /**
     * ============================================================================
     * @function: shortRateLimitIsRetriedThenBusy
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A per-minute 429 keeps the two retries and the "busy" message.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A brief rush is retried automatically.
     * ============================================================================
     */
    @Test
    void shortRateLimitIsRetriedThenBusy() {
        ResponseStatusException busy = answer(429, quota("GenerateRequestsPerMinutePerProjectPerModel", ""));
        assertFailure(429, "The AI service is busy; retry shortly.", busy);
        assertEquals(3, requests.get());
    }

    /**
     * ============================================================================
     * @function: otherFailuresSayWhatHappened
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   5xx and no connection are 503; other 4xx and unreadable 200 are 502. Google's text is
     *   not passed to the client.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Outages and rejected requests are not blamed on the API key.
     * ============================================================================
     */
    @Test
    void otherFailuresSayWhatHappened() {
        assertFailure(502, "unreadable", answer(200, "<html>not json</html>"));
        assertFailure(502, "unreadable", answer(200, ""));
        assertFailure(503, "temporarily unavailable; try again", answer(500, "<html>oops</html>"));
        ResponseStatusException rejected = answer(400,
                "{\"error\":{\"message\":\"google-raw-text\",\"status\":\"INVALID_ARGUMENT\"}}");
        assertFailure(502, "rejected", rejected);
        assertFalse(rejected.getReason().contains("google-raw-text"));
        stub.stop(0);
        assertFailure(503, "temporarily unavailable; try again", call(KEY));
    }

    /**
     * ============================================================================
     * @function: failuresAreLoggedWithoutSecrets
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   WARN carries HTTP status, error.status and one truncated line of error.message with the
     *   key redacted; never the key, system prompt or member message.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The team can diagnose a failure without exposing secrets or member data.
     * ============================================================================
     */
    @Test
    void failuresAreLoggedWithoutSecrets(CapturedOutput output) {
        answer(400, "{\"error\":{\"status\":\"INVALID_ARGUMENT\",\"message\":\"Bad key " + KEY + "\\nsecond line "
                + "x".repeat(400) + "past-the-limit\"}}");
        assertTrue(output.getAll().contains("WARN"));
        assertTrue(output.getAll().contains("http=400 status=INVALID_ARGUMENT message=Bad key [redacted] second line"));
        assertFalse(output.getAll().contains("past-the-limit"));

        answer(200, "not-json");
        assertTrue(output.getAll().contains("http=200"));

        assertFalse(output.getAll().contains(KEY));
        assertFalse(output.getAll().contains("member-private-message"));
        assertFalse(output.getAll().contains("system-prompt-text"));
    }

    /**
     * ============================================================================
     * @function: unsendableKeyIsNeverEchoed
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A key with a character HTTP cannot carry is a 503 that does not quote the key.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A badly pasted key is reported without being exposed.
     * ============================================================================
     */
    @Test
    void unsendableKeyIsNeverEchoed(CapturedOutput output) {
        ResponseStatusException bad = call(KEY + "”");
        assertFailure(503, "Check GEMINI_API_KEY.", bad);
        assertFalse(bad.getMessage().contains(KEY));
        assertFalse(output.getAll().contains(KEY));
    }

    private ResponseStatusException answer(int status, String body) {
        code = status;
        reply = body;
        requests.set(0);
        return call(KEY);
    }

    private ResponseStatusException call(String apiKey) {
        GeminiGateway gateway = new GeminiGateway(apiKey, baseUrl, "test-model");
        List<JsonNode> history = List.of(JsonMapper.builder().build()
                .readTree("{\"role\":\"user\",\"parts\":[{\"text\":\"member-private-message\"}]}"));
        return assertThrows(ResponseStatusException.class,
                () -> gateway.complete("system-prompt-text", history, List.of()));
    }

    private static String quota(String quotaId, String moreDetails) {
        return "{\"error\":{\"code\":429,\"message\":\"You exceeded your current quota.\","
                + "\"status\":\"RESOURCE_EXHAUSTED\",\"details\":[{\"@type\":"
                + "\"type.googleapis.com/google.rpc.QuotaFailure\",\"violations\":[{\"quotaId\":\"" + quotaId
                + "\",\"quotaValue\":\"20\"}]}" + moreDetails + "]}}";
    }

    private static void assertFailure(int status, String reasonPart, ResponseStatusException actual) {
        assertEquals(status, actual.getStatusCode().value(), actual.getReason());
        assertTrue(actual.getReason().contains(reasonPart), actual.getReason());
    }
}

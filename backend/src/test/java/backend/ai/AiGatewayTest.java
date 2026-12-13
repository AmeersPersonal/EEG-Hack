package backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.server.ResponseStatusException;

import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageParam;

import backend.mcp.BiltConnector;

/**
 * ============================================================================
 * @file: AiGatewayTest
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Claude request shape and failure handling against a loopback stub: client status and
 *   wording, SDK retry counts and what is logged. The real API is never called.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that an AI outage is explained correctly and leaves a safe trace for the team.
 * ============================================================================
 */
@ExtendWith(OutputCaptureExtension.class)
class AiGatewayTest {

    private static final String KEY = "test-secret-key";
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicReference<String> lastRequest = new AtomicReference<>("");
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
     *   Stub on an ephemeral loopback port answering with the current code and reply, with a
     *   1 ms retry-after so SDK retries are quick and a request-id header. Records the last
     *   request body.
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
            lastRequest.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.getResponseHeaders().set("retry-after-ms", "1");
            exchange.getResponseHeaders().set("request-id", "req_test");
            exchange.sendResponseHeaders(code, bytes.length == 0 ? -1 : bytes.length);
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
     * @function: requestCarriesModelEffortCachingAndTools
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The body names the model, the system text, the effort, top-level cache_control and each
     *   tool with its schema; the reply's text and tool calls are read by block type.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The concierge asks Claude the right way and reads its answer correctly.
     * ============================================================================
     */
    @Test
    void requestCarriesModelEffortCachingAndTools() {
        code = 200;
        reply = ClaudeReplies.json("tool_use", ClaudeReplies.thinking(), ClaudeReplies.text("Checking."),
                ClaudeReplies.toolUse("toolu_1", "get_points", "{\"id\":\"BLT-1001\"}"));
        AiGateway gateway = new AiGateway(KEY, baseUrl, "claude-haiku-5-5", "low", 0, Duration.ofSeconds(10), false);
        BiltConnector.McpTool tool = new BiltConnector.McpTool("get_points", "Points balance.",
                Map.of("type", "object", "properties", Map.of("id", Map.of("type", "string")), "required", List.of("id")));
        Message message = gateway.complete("system-prompt-text", List.of(MessageParam.ofUser("hi")), List.of(tool));

        String body = lastRequest.get();
        assertTrue(body.contains("\"model\":\"claude-haiku-5-5\""), body);
        assertTrue(body.contains("system-prompt-text"), body);
        assertTrue(body.contains("\"effort\":\"low\""), body);
        assertTrue(body.contains("\"cache_control\":{\"type\":\"ephemeral\"}"), body);
        assertTrue(body.contains("\"name\":\"get_points\""), body);
        assertTrue(body.contains("\"required\":[\"id\"]"), body);
        assertFalse(body.contains("\"thinking\":{"), "thinking is left to the model's adaptive default");
        assertEquals("Checking.", AiGateway.text(message));
        assertEquals("toolu_1", AiGateway.toolCalls(message).get(0).id());
    }

    /**
     * ============================================================================
     * @function: setupProblemsNameTheSetting
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Missing key names ANTHROPIC_API_KEY without a request; 401/403 name it too; 404 names
     *   ANTHROPIC_MODEL.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The message points at the setting that is actually wrong.
     * ============================================================================
     */
    @Test
    void setupProblemsNameTheSetting() {
        ResponseStatusException missing = call("", 0);
        assertEquals(503, missing.getStatusCode().value());
        assertTrue(missing.getReason().contains("set ANTHROPIC_API_KEY"), missing.getReason());
        assertEquals(0, requests.get());

        assertFailure(503, "Check ANTHROPIC_API_KEY.", answer(401, ClaudeReplies.error("authentication_error", "x"), 0));
        assertFailure(503, "Check ANTHROPIC_API_KEY.", answer(403, ClaudeReplies.error("permission_error", "x"), 0));
        assertFailure(503, "Check ANTHROPIC_MODEL.", answer(404, ClaudeReplies.error("not_found_error", "x"), 0));
    }

    /**
     * ============================================================================
     * @function: rateLimitIsRetriedThenBusy
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A 429 is tried three times (the SDK's two retries), then 429 "busy".
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A brief rush is retried automatically.
     * ============================================================================
     */
    @Test
    void rateLimitIsRetriedThenBusy() {
        ResponseStatusException busy = answer(429, ClaudeReplies.error("rate_limit_error", "slow down"), 2);
        assertFailure(429, "The AI service is busy; retry shortly.", busy);
        assertEquals(3, requests.get());
    }

    /**
     * ============================================================================
     * @function: otherFailuresSayWhatHappened
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   5xx/529 and no connection are 503; other 4xx are 502; an unreadable 200 is 502.
     *   Anthropic's text is not passed to the client.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Outages and rejected requests are not blamed on the API key.
     * ============================================================================
     */
    @Test
    void otherFailuresSayWhatHappened() {
        assertFailure(502, "unreadable", answer(200, "<html>not json</html>", 0));
        assertFailure(503, "temporarily unavailable; try again", answer(500, "<html>oops</html>", 0));
        assertFailure(503, "temporarily unavailable; try again",
                answer(529, ClaudeReplies.error("overloaded_error", "Overloaded"), 0));
        ResponseStatusException rejected = answer(400, ClaudeReplies.error("invalid_request_error", "anthropic-raw-text"), 0);
        assertFailure(502, "rejected", rejected);
        assertFalse(rejected.getReason().contains("anthropic-raw-text"));
        stub.stop(0);
        assertFailure(503, "temporarily unavailable; try again", call(KEY, 0));
    }

    /**
     * ============================================================================
     * @function: failuresAreLoggedWithoutSecrets
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   WARN carries HTTP status, error type, request id and one truncated line of the message
     *   with the key redacted; never the key, system prompt or member message.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The team can diagnose a failure without exposing secrets or member data.
     * ============================================================================
     */
    @Test
    void failuresAreLoggedWithoutSecrets(CapturedOutput output) {
        answer(400, ClaudeReplies.error("invalid_request_error",
                "Bad key " + KEY + "\\nsecond line " + "x".repeat(400) + "past-the-limit"), 0);
        String log = output.getAll();
        assertTrue(log.contains("WARN"));
        assertTrue(log.contains("http=400"), log);
        assertTrue(log.contains("requestId=req_test"), log);
        assertTrue(log.contains("message=Bad key [redacted] second line"), log);
        assertFalse(log.contains("past-the-limit"));
        assertFalse(log.contains(KEY));
        assertFalse(log.contains("member-private-message"));
        assertFalse(log.contains("system-prompt-text"));
    }

    /**
     * ============================================================================
     * @function: unsendableKeyIsNeverEchoed
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A key with a character HTTP cannot carry is a 503 without a request, and the key is not
     *   quoted in the error or the log.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A badly pasted key is reported without being exposed.
     * ============================================================================
     */
    @Test
    void unsendableKeyIsNeverEchoed(CapturedOutput output) {
        ResponseStatusException bad = call(KEY + "”", 0);
        assertFailure(503, "Check ANTHROPIC_API_KEY.", bad);
        assertEquals(0, requests.get());
        assertFalse(bad.getMessage().contains(KEY));
        assertFalse(output.getAll().contains(KEY));
    }

    private ResponseStatusException answer(int status, String body, int retries) {
        code = status;
        reply = body;
        requests.set(0);
        return call(KEY, retries);
    }

    private ResponseStatusException call(String apiKey, int retries) {
        AiGateway gateway = new AiGateway(apiKey, baseUrl, "test-model", "", retries, Duration.ofSeconds(10), false);
        List<MessageParam> history = List.of(MessageParam.ofUser("member-private-message"));
        return assertThrows(ResponseStatusException.class,
                () -> gateway.complete("system-prompt-text", history, List.of()));
    }

    private static void assertFailure(int status, String reasonPart, ResponseStatusException actual) {
        assertEquals(status, actual.getStatusCode().value(), actual.getReason());
        assertTrue(actual.getReason().contains(reasonPart), actual.getReason());
    }
}

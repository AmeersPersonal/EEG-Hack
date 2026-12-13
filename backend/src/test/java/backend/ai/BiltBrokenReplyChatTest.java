package backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageParam;

import backend.auth.TokenManager;
import backend.demo.DemoData;
import backend.gaps.GapLog;
import backend.mcp.BiltConnector;
import backend.mcp.MCPCommunication;

/**
 * ============================================================================
 * @file: BiltBrokenReplyChatTest
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   A chat turn whose Bilt tools/call gets a broken reply. Real TokenManager, BiltConnector and
 *   MCPCommunication against a loopback stub; the model is mocked.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Automated proof that a half-delivered Bilt answer does not break the chat.
 * ============================================================================
 */
class BiltBrokenReplyChatTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SECRET = "RAW-BODY-MARKER";

    private final List<JsonNode> toolResponses = new ArrayList<>();
    private final GapLog gaps = new GapLog();
    private HttpServer stub;
    private TokenManager tokens;
    private ChatManager chat;

    private volatile String mode = "ok";
    private volatile int refreshStatus = 200;
    private volatile int expiresIn = 900;

    /**
     * ============================================================================
     * @function: start
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Stub on an ephemeral loopback port. The mocked model asks for get_points, then answers.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend Bilt and AI, so no real account is touched.
     * ============================================================================
     */
    @BeforeEach
    void start() throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/", this::stub);
        stub.start();
        String url = "http://127.0.0.1:" + stub.getAddress().getPort();
        tokens = new TokenManager(URI.create(url + "/token"), "test", Clock.systemUTC());

        AiGateway gateway = mock(AiGateway.class);
        when(gateway.complete(anyString(), any(), any())).thenAnswer(call -> {
            List<MessageParam> history = call.getArgument(1);
            var result = history.get(history.size() - 1).user()
                    .flatMap(user -> user.content().contentBlockParams())
                    .flatMap(blocks -> blocks.stream().flatMap(block -> block.toolResult().stream()).findFirst());
            if (result.isPresent()) {
                toolResponses.add(JSON.readTree(result.get().content().orElseThrow().string().orElseThrow()));
                return reply(ClaudeReplies.text("Done."), "end_turn");
            }
            return reply(ClaudeReplies.toolUse("toolu_1", "get_points", "{}"), "tool_use");
        });
        BiltConnector bilt = new BiltConnector(tokens, gaps, URI.create(url + "/mcp"), "");
        chat = new ChatManager(gateway, mock(RagManager.class), tokens,
                new MCPCommunication(bilt, tokens, new DemoData(true, ""), gaps));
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
     * @function: brokenReplyBecomesToolError
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Non-JSON, truncated, empty, non-JSON-RPC and dropped replies, as JSON and SSE: the turn
     *   succeeds, the model gets a fixed reason with none of the body, a gap is recorded, and the
     *   failure is not cached.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The concierge says it could not look that up, and can on the next try.
     * ============================================================================
     */
    @ParameterizedTest
    @ValueSource(strings = {"html", "truncated", "empty", "notRpc", "dropped", "sseTruncated", "sseDropped"})
    void brokenReplyBecomesToolError(String broken) {
        signIn();
        mode = broken;
        ChatManager.Reply first = chat.chat(null, "my points?");
        assertEquals("Done.", first.reply());
        JsonNode response = toolResponses.get(0);
        assertEquals("Bilt MCP sent an unreadable reply.", response.path("error").asString());
        assertFalse(response.has("result"));
        assertFalse(response.toString().contains(SECRET));
        assertTrue(gaps.all().stream().anyMatch(g -> g.id().equals("mcp.call-failed.get_points")));

        mode = "ok";
        chat.chat(first.conversationId(), "again?");
        assertEquals("1200 points", toolResponses.get(1).path("result").asString());
    }

    /**
     * ============================================================================
     * @function: otherFailuresKeepTheirReason
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   An HTTP error and a rejected sign-in during tools/call reach the model as before.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Known failures are still reported for what they are.
     * ============================================================================
     */
    @Test
    void otherFailuresKeepTheirReason() {
        signIn();
        mode = "500";
        chat.chat(null, "my points?");
        assertEquals("Bilt MCP returned HTTP 500", toolResponses.get(0).path("error").asString());

        expiresIn = 60;
        signIn();
        mode = "rejectAtCall";
        chat.chat(null, "my points?");
        assertEquals("Bilt rejected the sign-in (HTTP 400). Sign in again.",
                toolResponses.get(1).path("error").asString());
        assertFalse(tokens.signedIn());
    }

    /**
     * ============================================================================
     * @function: signIn
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Signs in through the stub token endpoint.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend member sign-in.
     * ============================================================================
     */
    private void signIn() {
        tokens.exchangeCode("code", "verifier", "http://127.0.0.1/callback");
    }

    /**
     * ============================================================================
     * @function: reply
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A model turn holding a thinking block and the given content block.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Test helper.
     * ============================================================================
     */
    private static Message reply(String block, String stopReason) {
        return ClaudeReplies.message(stopReason, ClaudeReplies.thinking(), block);
    }

    /**
     * ============================================================================
     * @function: stub
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Fake token endpoint and MCP server; only tools/call is affected by mode. "dropped" modes
     *   declare a longer Content-Length than they send, so the connection is cut mid-response.
     *   "rejectAtCall" rejects the token refresh that precedes the tool call.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend Bilt that can misbehave on demand.
     * ============================================================================
     */
    private void stub(HttpExchange exchange) throws IOException {
        String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (exchange.getRequestURI().getPath().equals("/token")) {
            boolean refresh = request.contains("grant_type=refresh_token");
            send(exchange, refresh ? refreshStatus : 200, "application/json",
                    "{\"access_token\":\"t\",\"refresh_token\":\"r\",\"expires_in\":" + expiresIn + "}");
            return;
        }
        refreshStatus = 200;
        JsonNode rpc = JSON.readTree(request);
        if (!rpc.has("id")) {
            send(exchange, 202, "application/json", "");
            return;
        }
        String method = rpc.path("method").asString();
        String start = "{\"jsonrpc\":\"2.0\",\"id\":" + rpc.path("id").asLong() + ",\"result\":";
        String cut = start + "{\"content\":[{\"type\":\"text\",\"text\":\"" + SECRET;
        if (method.equals("tools/list")) {
            // The next request is the tool call: with a short-lived token it refreshes first.
            refreshStatus = mode.equals("rejectAtCall") ? 400 : 200;
            send(exchange, 200, "application/json", start + "{\"tools\":[{\"name\":\"get_points\","
                    + "\"inputSchema\":{\"type\":\"object\"},\"annotations\":{\"readOnlyHint\":true}}]}}");
            return;
        }
        if (!method.equals("tools/call")) {
            send(exchange, 200, "application/json", start + "{}}");
            return;
        }
        switch (mode) {
            case "html" -> send(exchange, 200, "application/json", "<html>" + SECRET + "</html>");
            case "truncated" -> send(exchange, 200, "application/json", cut);
            case "empty" -> send(exchange, 200, "application/json", "");
            case "notRpc" -> send(exchange, 200, "application/json", "{\"message\":\"" + SECRET + "\"}");
            case "dropped" -> drop(exchange, "application/json", cut);
            case "sseTruncated" -> send(exchange, 200, "text/event-stream", "data: " + cut);
            case "sseDropped" -> drop(exchange, "text/event-stream", "data: " + cut);
            case "500" -> send(exchange, 500, "application/json", SECRET);
            default -> send(exchange, 200, "application/json",
                    start + "{\"content\":[{\"type\":\"text\",\"text\":\"1200 points\"}]}}");
        }
    }

    /**
     * ============================================================================
     * @function: send
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Writes a complete response; an empty body is sent with no content.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Test helper.
     * ============================================================================
     */
    private static void send(HttpExchange exchange, int code, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(code, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    /**
     * ============================================================================
     * @function: drop
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Sends part of the declared length, then closes the connection.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Pretends the network died half way through an answer.
     * ============================================================================
     */
    private static void drop(HttpExchange exchange, String type, String body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(200, 10_000);
        OutputStream out = exchange.getResponseBody();
        out.write(body.getBytes(StandardCharsets.UTF_8));
        out.flush();
        exchange.close();
    }
}

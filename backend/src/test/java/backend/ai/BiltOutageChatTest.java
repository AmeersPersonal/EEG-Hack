package backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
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

import com.anthropic.core.ObjectMappers;
import com.anthropic.models.messages.MessageParam;

import backend.auth.TokenManager;
import backend.demo.DemoData;
import backend.gaps.GapLog;
import backend.mcp.BiltConnector;
import backend.mcp.MCPCommunication;

/**
 * ============================================================================
 * @file: BiltOutageChatTest
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Signed-in chat while Bilt MCP fails. Real TokenManager, BiltConnector, MCPCommunication and
 *   demo tool list; token endpoint and MCP are a loopback stub; the model is mocked.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Automated proof that a Bilt outage does not take the concierge down.
 * ============================================================================
 */
class BiltOutageChatTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String NOTE = "temporarily unreachable";
    private static final String BACK = "Disregard the earlier note";

    /**
     * ============================================================================
     * @function: Turn
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   What one model call was sent: system text, each history message as JSON, tool names.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   What the AI was told.
     * ============================================================================
     */
    private record Turn(String system, List<String> history, List<String> tools) {

        /** The text of the last Bilt note in the history, or "" if there is none. */
        String lastNote() {
            for (int i = history.size() - 1; i >= 0; i--) {
                if (history.get(i).contains("\"role\":\"system\"")) {
                    return history.get(i);
                }
            }
            return "";
        }
    }

    private final List<Turn> sent = new ArrayList<>();
    private final GapLog gaps = new GapLog();
    private HttpServer stub;
    private TokenManager tokens;
    private ChatManager chat;

    private volatile int mcpStatus = 200;
    private volatile String mcpGarbage;
    private volatile int refreshStatus = 200;
    private volatile int expiresIn = 900;

    /**
     * ============================================================================
     * @function: start
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Starts the stub on an ephemeral loopback port and wires the chat to it.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend Bilt, so no real account is touched.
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
            List<BiltConnector.McpTool> tools = call.getArgument(2);
            List<MessageParam> history = call.getArgument(1);
            List<String> messages = new ArrayList<>();
            for (MessageParam message : history) {
                messages.add(ObjectMappers.jsonMapper().writeValueAsString(message));
            }
            sent.add(new Turn(call.getArgument(0), messages, tools.stream().map(BiltConnector.McpTool::name).toList()));
            return ClaudeReplies.answer("Hello.");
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
     * @function: outageThenRecovery
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   With MCP answering 500 or 429, turns succeed with demo tools, one outage note (a system
     *   message in the history) and a gap. Once MCP is back the same conversation gets the Bilt
     *   tools and a note cancelling the outage; the system text is unchanged; earlier turns keep
     *   their messages but lose their thinking blocks (they were bound to the old tool list); the
     *   tools stay afterwards.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The member keeps chatting through an outage and gets account lookups back automatically.
     * ============================================================================
     */
    @ParameterizedTest
    @ValueSource(ints = {500, 429})
    void outageThenRecovery(int status) {
        signIn();
        mcpStatus = status;
        ChatManager.Reply first = chat.chat(null, "hi");
        assertEquals("Hello.", first.reply());
        chat.chat(first.conversationId(), "still there?");
        assertDemoOnly(sent.get(0));
        assertDemoOnly(sent.get(1));
        assertTrue(gaps.all().stream().anyMatch(g -> g.id().equals("mcp.tools-unavailable") && g.count() == 2));

        mcpStatus = 200;
        chat.chat(first.conversationId(), "my points?");
        Turn back = sent.get(2);
        assertTrue(back.tools().contains("get_loyalty_user"), back.tools().toString());
        assertTrue(back.tools().containsAll(sent.get(0).tools()), back.tools().toString());
        assertEquals(sent.get(0).system(), back.system());
        assertTrue(back.lastNote().contains(BACK), back.lastNote());
        assertEquals(1, sent.get(1).history().stream().filter(m -> m.contains(NOTE)).count(), "the note is said once");
        assertTrue(sent.get(1).history().stream().anyMatch(m -> m.contains("\"type\":\"thinking\"")));
        assertTrue(back.history().stream().noneMatch(m -> m.contains("\"type\":\"thinking\"")));
        for (int i = 0; i < sent.get(1).history().size(); i++) {
            if (!sent.get(1).history().get(i).contains("\"role\":\"assistant\"")) {
                assertEquals(sent.get(1).history().get(i), back.history().get(i));
            }
        }

        mcpStatus = status;
        chat.chat(first.conversationId(), "thanks");
        assertEquals(back.tools(), sent.get(3).tools());
    }

    /**
     * ============================================================================
     * @function: unreadableReply
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A 200 that is not JSON (a maintenance page) is treated as unreachable.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A broken Bilt page does not break the chat.
     * ============================================================================
     */
    @Test
    void unreadableReply() {
        signIn();
        mcpGarbage = "<html>Down for maintenance</html>";
        assertEquals("Hello.", chat.chat(null, "hi").reply());
        assertDemoOnly(sent.get(0));
    }

    /**
     * ============================================================================
     * @function: biltDownEntirely
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Nothing listening on the MCP port: the turn still succeeds.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Bilt being offline does not take the concierge offline.
     * ============================================================================
     */
    @Test
    void biltDownEntirely() {
        signIn();
        stub.stop(0);
        assertEquals("Hello.", chat.chat(null, "hi").reply());
        assertDemoOnly(sent.get(0));
    }

    /**
     * ============================================================================
     * @function: rejectedSignInWhileListing
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The token refresh is rejected during tools/list, which signs the member out. The turn
     *   succeeds, and the returned conversation is still usable on the next turn.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   An expired Bilt session does not lose the member's chat.
     * ============================================================================
     */
    @Test
    void rejectedSignInWhileListing() {
        expiresIn = 60;
        signIn();
        refreshStatus = 400;
        ChatManager.Reply first = chat.chat(null, "hi");
        assertFalse(tokens.signedIn());
        assertDemoOnly(sent.get(0));

        ChatManager.Reply second = chat.chat(first.conversationId(), "again");
        assertEquals(first.conversationId(), second.conversationId());
        assertTrue(sent.get(1).lastNote().contains(BACK), sent.get(1).lastNote());
        assertEquals(sent.get(0).history().get(0), sent.get(1).history().get(0));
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
     * @function: assertDemoOnly
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Only sim_lava_ tools were offered, and the latest note in the history says Bilt is
     *   unreachable.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The concierge is honest about what it cannot see.
     * ============================================================================
     */
    private static void assertDemoOnly(Turn turn) {
        assertFalse(turn.tools().isEmpty());
        assertTrue(turn.tools().stream().allMatch(t -> t.startsWith("sim_lava_")), turn.tools().toString());
        assertTrue(turn.lastNote().contains(NOTE), "model must be told Bilt is unreachable");
    }

    /**
     * ============================================================================
     * @function: stub
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Fake token endpoint and MCP server (initialize, notification, tools/list) with switchable
     *   failures.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend Bilt that can be broken on demand.
     * ============================================================================
     */
    private void stub(HttpExchange exchange) throws IOException {
        String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        int code = 200;
        String body = "{}";
        if (exchange.getRequestURI().getPath().equals("/token")) {
            if (request.contains("grant_type=refresh_token")) {
                code = refreshStatus;
            }
            if (code == 200) {
                body = "{\"access_token\":\"t\",\"refresh_token\":\"r\",\"expires_in\":" + expiresIn + "}";
            }
        } else if (mcpGarbage != null) {
            body = mcpGarbage;
        } else if (mcpStatus != 200) {
            code = mcpStatus;
        } else {
            JsonNode rpc = JSON.readTree(request);
            if (!rpc.has("id")) {
                code = 202;
            } else {
                String result = rpc.path("method").asString().equals("tools/list")
                        ? "{\"tools\":[{\"name\":\"get_loyalty_user\",\"description\":\"Points\","
                                + "\"inputSchema\":{\"type\":\"object\"},\"annotations\":{\"readOnlyHint\":true}}]}"
                        : "{}";
                body = "{\"jsonrpc\":\"2.0\",\"id\":" + rpc.path("id").asLong() + ",\"result\":" + result + "}";
            }
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(code, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}

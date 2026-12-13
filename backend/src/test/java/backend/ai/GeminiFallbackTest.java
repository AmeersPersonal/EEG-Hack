package backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.anthropic.core.ObjectMappers;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageParam;

import backend.auth.TokenManager;
import backend.mcp.MCPCommunication;

/**
 * ============================================================================
 * @file: GeminiFallbackTest
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   When the Gemini backup takes over from Claude, the cooldown, what Gemini is sent and what
 *   is stored for Claude afterwards. Both models are mocked.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that the concierge keeps answering when Claude is down or out of credit.
 * ============================================================================
 */
class GeminiFallbackTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private AiGateway claude;
    private GeminiGateway gemini;
    private MCPCommunication mcp;
    private final List<List<JsonNode>> geminiSent = new ArrayList<>();
    private final List<String> claudeSent = new ArrayList<>();

    /**
     * ============================================================================
     * @function: start
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Mocks: Claude (set per test), a configured Gemini answering "From Gemini.", no tools.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend Claude and a pretend backup.
     * ============================================================================
     */
    @BeforeEach
    void start() {
        claude = mock(AiGateway.class);
        gemini = mock(GeminiGateway.class);
        when(gemini.configured()).thenReturn(true);
        when(gemini.complete(anyString(), any(), any())).thenAnswer(call -> {
            geminiSent.add(new ArrayList<>(call.<List<JsonNode>>getArgument(1)));
            return JSON.readTree("""
                    {"candidates":[{"finishReason":"STOP","content":{"role":"model","parts":[{"text":"From Gemini."}]}}]}""");
        });
        mcp = mock(MCPCommunication.class);
        when(mcp.tools()).thenReturn(new MCPCommunication.Toolbox(List.of(), false));
    }

    /**
     * ============================================================================
     * @function: claudeOutageHandsOverThenCoolsDown
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Claude's 429 makes Gemini answer the turn; during the cooldown the next turn goes
     *   straight to Gemini, which sees the earlier exchange as text.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Out of credit or rate-limited, the member still gets answers, without waiting on Claude.
     * ============================================================================
     */
    @Test
    void claudeOutageHandsOverThenCoolsDown() {
        when(claude.complete(anyString(), any(), any()))
                .thenThrow(new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "busy"));
        ChatManager chat = chat(Duration.ofMinutes(5));

        ChatManager.Reply first = chat.chat(null, "hi");
        assertEquals("From Gemini.", first.reply());
        assertEquals("From Gemini.", chat.chat(first.conversationId(), "and then?").reply());

        verify(claude, times(1)).complete(anyString(), any(), any());
        List<JsonNode> second = geminiSent.get(1);
        assertEquals("user", second.get(0).path("role").asString());
        assertTrue(second.get(0).path("parts").path(0).path("text").asString().startsWith("hi"));
        assertEquals("model", second.get(1).path("role").asString());
        assertEquals("From Gemini.", second.get(1).path("parts").path(0).path("text").asString());
    }

    /**
     * ============================================================================
     * @function: claudeResumesAfterCooldown
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   With no cooldown, the turn after a 503 goes to Claude again, whose history holds
     *   Gemini's answer as plain assistant text.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Claude takes over again as soon as it is back, mid-conversation.
     * ============================================================================
     */
    @Test
    void claudeResumesAfterCooldown() {
        List<Message> claudeReplies = new ArrayList<>();
        when(claude.complete(anyString(), any(), any())).thenAnswer(call -> {
            claudeSent.add(ObjectMappers.jsonMapper().writeValueAsString(call.getArgument(1)));
            if (claudeReplies.isEmpty()) {
                claudeReplies.add(ClaudeReplies.answer("From Claude."));
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "down");
            }
            return claudeReplies.get(0);
        });
        ChatManager chat = chat(Duration.ZERO);

        ChatManager.Reply first = chat.chat(null, "hi");
        assertEquals("From Gemini.", first.reply());
        assertEquals("From Claude.", chat.chat(first.conversationId(), "again").reply());
        String history = claudeSent.get(1);
        assertTrue(history.contains("\"role\":\"assistant\"") && history.contains("From Gemini."), history);
    }

    /**
     * ============================================================================
     * @function: otherFailuresAreNotHandedOver
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A 502 from Claude is thrown, not handed over; with no Gemini key a 429 is thrown too.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The backup covers Claude being unavailable, not every error.
     * ============================================================================
     */
    @Test
    void otherFailuresAreNotHandedOver() {
        when(claude.complete(anyString(), any(), any()))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "rejected"));
        ResponseStatusException rejected = assertThrows(ResponseStatusException.class,
                () -> chat(Duration.ofMinutes(5)).chat(null, "hi"));
        assertEquals(502, rejected.getStatusCode().value());
        verify(gemini, never()).complete(anyString(), any(), any());

        when(gemini.configured()).thenReturn(false);
        doThrow(new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "busy"))
                .when(claude).complete(anyString(), any(), any());
        ResponseStatusException busy = assertThrows(ResponseStatusException.class,
                () -> chat(Duration.ofMinutes(5)).chat(null, "hi"));
        assertEquals(429, busy.getStatusCode().value());
    }

    /**
     * ============================================================================
     * @function: contentsAreTextOnly
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Thinking, tool_use and tool_result are dropped, model text is merged, a system message
     *   becomes a user note.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Gemini gets the conversation without Claude's internals.
     * ============================================================================
     */
    @Test
    void contentsAreTextOnly() {
        Message toolTurn = ClaudeReplies.message("tool_use", ClaudeReplies.thinking(),
                ClaudeReplies.text("Let me check."), ClaudeReplies.toolUse("toolu_1", "get_points", "{}"));
        List<MessageParam> history = List.of(MessageParam.ofUser("hi"), toolTurn.toParam(),
                MessageParam.ofUserOfContentBlockParams(List.of(AiGateway.runTool(
                        toolTurn.content().get(2).toolUse().orElseThrow(), mcpReturning(), new java.util.HashMap<>()))),
                ClaudeReplies.answer("You have 500.").toParam(), MessageParam.ofSystem("Bilt is back."));

        List<JsonNode> contents = GeminiFallback.contents(history);

        assertEquals(3, contents.size(), contents.toString());
        assertEquals("hi", contents.get(0).path("parts").path(0).path("text").asString());
        assertEquals("model", contents.get(1).path("role").asString());
        assertEquals(2, contents.get(1).path("parts").size());
        assertEquals("You have 500.", contents.get(1).path("parts").path(1).path("text").asString());
        assertEquals("[System note] Bilt is back.", contents.get(2).path("parts").path(0).path("text").asString());
        assertFalse(contents.toString().contains("toolu_1"));
    }

    private ChatManager chat(Duration cooldown) {
        return new ChatManager(claude, mock(RagManager.class), mock(TokenManager.class), mcp,
                new GeminiFallback(gemini, mcp, cooldown));
    }

    private static MCPCommunication mcpReturning() {
        MCPCommunication tools = mock(MCPCommunication.class);
        when(tools.call(anyString(), any(), any())).thenReturn(new MCPCommunication.Result(
                MCPCommunication.Source.BILT, "get_points", false, true, "500", null, java.time.Instant.now()));
        return tools;
    }
}

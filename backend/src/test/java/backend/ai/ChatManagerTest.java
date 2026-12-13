package backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.anthropic.core.ObjectMappers;
import com.anthropic.models.messages.Message;
import com.fasterxml.jackson.databind.JsonNode;

import backend.auth.TokenManager;
import backend.demo.DemoData;
import backend.gaps.GapLog;
import backend.mcp.BiltConnector;
import backend.mcp.MCPCommunication;

/**
 * ============================================================================
 * @file: ChatManagerTest
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Tests the Claude tool-use loop with the model and Bilt mocked.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Automated proof that the concierge can look something up and then answer.
 * ============================================================================
 */
class ChatManagerTest {

    /**
     * ============================================================================
     * @function: runsToolThenAnswers
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A tool_use is executed and returned as a tool_result with its id and result, and the
     *   model's turn (with its thinking signature) is replayed unchanged.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The concierge uses real lookups in its answer.
     * ============================================================================
     */
    @Test
    void runsToolThenAnswers() throws Exception {
        AiGateway gateway = mock(AiGateway.class);
        BiltConnector bilt = mock(BiltConnector.class);
        TokenManager tokens = mock(TokenManager.class);
        when(tokens.signedIn()).thenReturn(true);
        when(bilt.listTools()).thenReturn(List.of());
        when(bilt.callTool(anyString(), anyMap(), anyMap())).thenReturn("500 points");

        List<Message> replies = new ArrayList<>(List.of(
                ClaudeReplies.message("tool_use", ClaudeReplies.thinking(),
                        ClaudeReplies.toolUse("toolu_1", "get_points", "{}")),
                ClaudeReplies.answer("You have 500 points.")));
        List<String> sent = new ArrayList<>();
        when(gateway.complete(anyString(), any(), any())).thenAnswer(call -> {
            sent.add(ObjectMappers.jsonMapper().writeValueAsString(call.getArgument(1)));
            return replies.remove(0);
        });

        ChatManager chat = new ChatManager(gateway, mock(RagManager.class), tokens,
                new MCPCommunication(bilt, tokens, mock(DemoData.class), new GapLog()));

        assertEquals("You have 500 points.", chat.chat(null, "My points?").reply());
        JsonNode second = ObjectMappers.jsonMapper().readTree(sent.get(1));
        assertEquals("assistant", second.path(1).path("role").asText());
        assertEquals("sig", second.path(1).path("content").path(0).path("signature").asText());
        JsonNode result = second.path(2).path("content").path(0);
        assertEquals("tool_result", result.path("type").asText());
        assertEquals("toolu_1", result.path("tool_use_id").asText());
        assertTrue(result.path("content").asText().contains("\"result\":\"500 points\""), result.toString());
        assertFalse(result.path("is_error").asBoolean());
    }

    /**
     * ============================================================================
     * @function: refusalIsAnsweredAndNotStored
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   stop_reason refusal returns the fixed refusal text and no conversation id.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A declined request gets a polite no.
     * ============================================================================
     */
    @Test
    void refusalIsAnsweredAndNotStored() {
        AiGateway gateway = mock(AiGateway.class);
        when(gateway.complete(anyString(), any(), any())).thenReturn(ClaudeReplies.message("refusal"));
        MCPCommunication mcp = mock(MCPCommunication.class);
        when(mcp.tools()).thenReturn(new MCPCommunication.Toolbox(List.of(), false));
        ChatManager chat = new ChatManager(gateway, mock(RagManager.class), mock(TokenManager.class), mcp);

        ChatManager.Reply reply = chat.chat(null, "something");
        assertEquals("Sorry, I can't help with that request.", reply.reply());
        assertNull(reply.conversationId());
    }
}

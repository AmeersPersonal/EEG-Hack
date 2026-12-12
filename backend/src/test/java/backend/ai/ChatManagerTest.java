package backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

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
 *   Tests the Gemini tool-call loop with the model and Bilt mocked.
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
     *   A functionCall is executed and returned with its id and result, and the model's turn
     *   (with its thoughtSignature) is replayed unchanged.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The concierge uses real lookups in its answer.
     * ============================================================================
     */
    @Test
    void runsToolThenAnswers() {
        JsonMapper json = JsonMapper.builder().build();
        AiGateway gateway = mock(AiGateway.class);
        BiltConnector bilt = mock(BiltConnector.class);
        TokenManager tokens = mock(TokenManager.class);
        when(tokens.signedIn()).thenReturn(true);
        when(bilt.listTools()).thenReturn(List.of());
        when(bilt.callTool(anyString(), anyMap(), anyMap())).thenReturn("500 points");

        List<JsonNode> replies = new ArrayList<>(List.of(
                json.readTree("""
                        {"candidates":[{"finishReason":"STOP","content":{"role":"model","parts":[
                         {"functionCall":{"id":"c1","name":"get_points","args":{}},"thoughtSignature":"sig"}]}}]}"""),
                json.readTree("""
                        {"candidates":[{"finishReason":"STOP","content":{"role":"model","parts":[
                         {"text":"You have 500 points."}]}}]}""")));
        List<String> sent = new ArrayList<>();
        when(gateway.complete(anyString(), any(), any())).thenAnswer(call -> {
            sent.add(json.writeValueAsString(call.getArgument(1)));
            return replies.remove(0);
        });

        ChatManager chat = new ChatManager(gateway, mock(RagManager.class), tokens,
                new MCPCommunication(bilt, tokens, mock(DemoData.class), new GapLog()));

        assertEquals("You have 500 points.", chat.chat(null, "My points?").reply());
        JsonNode second = json.readTree(sent.get(1));
        assertEquals("sig", second.path(1).path("parts").path(0).path("thoughtSignature").asString());
        JsonNode result = second.path(2).path("parts").path(0).path("functionResponse");
        assertEquals("c1", result.path("id").asString());
        assertEquals("500 points", result.path("response").path("result").asString());
    }
}

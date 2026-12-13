package backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import backend.auth.TokenManager;
import backend.mcp.MCPCommunication;

/**
 * ============================================================================
 * @file: ChatEvictionTest
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Which conversation is dropped past the limit of 50. Real AiGateway against a loopback stub,
 *   signed out, Bilt mocked.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Automated proof that a chat still in use is not thrown away.
 * ============================================================================
 */
class ChatEvictionTest {

    private HttpServer stub;
    private ChatManager chat;

    /**
     * ============================================================================
     * @function: start
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Starts a fake Gemini on an ephemeral loopback port that always answers with text.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend AI, so no real service is called.
     * ============================================================================
     */
    @BeforeEach
    void start() throws IOException {
        byte[] reply = ClaudeReplies.json("end_turn", ClaudeReplies.text("Hello.")).getBytes(StandardCharsets.UTF_8);
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, reply.length);
            exchange.getResponseBody().write(reply);
            exchange.close();
        });
        stub.start();
        MCPCommunication mcp = mock(MCPCommunication.class);
        when(mcp.tools()).thenReturn(new MCPCommunication.Toolbox(List.of(), false));
        AiGateway gateway = new AiGateway("test-key", "http://127.0.0.1:" + stub.getAddress().getPort(), "test", "",
                0, java.time.Duration.ofSeconds(10), false);
        chat = new ChatManager(gateway, mock(RagManager.class), mock(TokenManager.class), mcp);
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
     * @function: leastRecentlyUsedIsDropped
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Conversation A is used again after 25 newer ones; 25 more take the total past 50. A still
     *   answers, and the least recently used one is 404.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The chat the member just used stays; the one left idle longest goes.
     * ============================================================================
     */
    @Test
    void leastRecentlyUsedIsDropped() {
        String used = open();
        String idle = open();
        for (int i = 1; i < 25; i++) {
            open();
        }
        chat.chat(used, "still here");
        for (int i = 0; i < 25; i++) {
            open();
        }

        assertEquals(used, chat.chat(used, "and now?").conversationId());
        ResponseStatusException dropped = assertThrows(ResponseStatusException.class, () -> chat.chat(idle, "hi"));
        assertEquals(HttpStatus.NOT_FOUND, dropped.getStatusCode());
    }

    /**
     * ============================================================================
     * @function: open
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Starts a conversation and returns its id.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Test helper.
     * ============================================================================
     */
    private String open() {
        return chat.chat(null, "hi").conversationId();
    }
}

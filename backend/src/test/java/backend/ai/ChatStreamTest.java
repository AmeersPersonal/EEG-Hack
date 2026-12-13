package backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;

import com.anthropic.models.messages.Message;

import backend.auth.TokenManager;
import backend.mcp.MCPCommunication;

/**
 * ============================================================================
 * @file: ChatStreamTest
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Streaming reassembly against a loopback stand-in, and concurrent conversations.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proves answers arrive in pieces and members do not queue behind each other.
 * ============================================================================
 */
class ChatStreamTest {

    /**
     * ============================================================================
     * @function: streamPassesTextOnAndRebuildsTheReply
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Thinking is not passed on; the text deltas are, and the accumulated Message keeps the
     *   stop reason, both blocks and the thinking signature.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The member sees the answer, not the model's notes.
     * ============================================================================
     */
    @Test
    void streamPassesTextOnAndRebuildsTheReply() throws IOException {
        HttpServer stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/", exchange -> {
            byte[] body = ClaudeReplies.sse(true, "Hel", "lo").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        stub.start();
        try {
            AiGateway gateway = gateway(stub, Duration.ofSeconds(10));
            List<String> pieces = new ArrayList<>();

            Message reply = gateway.stream("system", List.of(), List.of(), pieces::add);

            assertEquals(List.of("Hel", "lo"), pieces);
            assertEquals("end_turn", reply.stopReason().orElseThrow().toString());
            assertEquals(2, reply.content().size());
            assertEquals("sig", reply.content().get(0).thinking().orElseThrow().signature());
            assertEquals("Hello", AiGateway.text(reply));
        } finally {
            stub.stop(0);
        }
    }

    /**
     * ============================================================================
     * @function: stalledStreamIsCutOff
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A stream that stops mid-answer ends at the request time limit with an error, not never.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A stuck answer does not hang the chat.
     * ============================================================================
     */
    @Test
    void stalledStreamIsCutOff() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        HttpServer stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(ClaudeReplies.sse(false, "a").getBytes(StandardCharsets.UTF_8));
            exchange.getResponseBody().flush();
            try {
                release.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        stub.start();
        try {
            AiGateway gateway = gateway(stub, Duration.ofMillis(500));

            CompletableFuture<Object> outcome = CompletableFuture.supplyAsync(
                    () -> (Object) gateway.stream("system", List.of(), List.of(), text -> { }))
                    .exceptionally(e -> e);

            Object result = outcome.get(8, TimeUnit.SECONDS);
            assertTrue(result instanceof Throwable, String.valueOf(result));
        } finally {
            release.countDown();
            stub.stop(0);
        }
    }

    /**
     * ============================================================================
     * @function: otherConversationsDoNotWait
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A second chat finishes while the first is still inside its model call.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One slow answer does not hold up everyone else.
     * ============================================================================
     */
    @Test
    void otherConversationsDoNotWait() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AiGateway gateway = mock(AiGateway.class);
        Message answer = ClaudeReplies.answer("ok");
        when(gateway.complete(anyString(), any(), any())).thenAnswer(call -> {
            if (call.getArgument(1).toString().contains("slow")) {
                entered.countDown();
                release.await(10, TimeUnit.SECONDS);
            }
            return answer;
        });
        MCPCommunication mcp = mock(MCPCommunication.class);
        when(mcp.tools()).thenReturn(new MCPCommunication.Toolbox(List.of(), false));
        ChatManager chat = new ChatManager(gateway, mock(RagManager.class), mock(TokenManager.class), mcp);

        CompletableFuture<ChatManager.Reply> slow = CompletableFuture.supplyAsync(() -> chat.chat(null, "slow"));
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        assertEquals("ok", CompletableFuture.supplyAsync(() -> chat.chat(null, "quick")).get(5, TimeUnit.SECONDS).reply());
        release.countDown();
        assertEquals("ok", slow.get(5, TimeUnit.SECONDS).reply());
    }

    private static AiGateway gateway(HttpServer stub, Duration limit) {
        return new AiGateway("test-key", "http://127.0.0.1:" + stub.getAddress().getPort(), "test", "", 0, limit, false);
    }
}

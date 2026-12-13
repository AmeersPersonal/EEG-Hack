package backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

import tools.jackson.databind.JsonNode;


/**
 * ============================================================================
 * @file: GeminiStreamTest
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Backup (Gemini) streaming reassembly against a loopback stand-in.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proves backup answers arrive in pieces and a stuck one is cut off.
 * ============================================================================
 */
class GeminiStreamTest {

    /**
     * ============================================================================
     * @function: streamPassesTextOnAndRebuildsTheReply
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Thought text is not passed on; all parts, the finish reason and the signature survive.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The member sees the answer, not the model's notes.
     * ============================================================================
     */
    @Test
    void streamPassesTextOnAndRebuildsTheReply() throws IOException {
        HttpServer stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/", exchange -> {
            byte[] body = """
                    data: {"candidates":[{"content":{"parts":[{"text":"hmm","thought":true},{"text":"Hel"}]}}]}

                    data: {"candidates":[{"content":{"parts":[{"text":"lo","thoughtSignature":"sig"}]},"finishReason":"STOP"}]}

                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        stub.start();
        try {
            GeminiGateway gateway = new GeminiGateway("test-key", "http://127.0.0.1:" + stub.getAddress().getPort(), "test");
            List<String> pieces = new ArrayList<>();

            JsonNode reply = gateway.stream("system", List.of(), List.of(), pieces::add);

            assertEquals(List.of("Hel", "lo"), pieces);
            JsonNode candidate = reply.path("candidates").path(0);
            assertEquals("STOP", candidate.path("finishReason").asString(""));
            assertEquals(3, candidate.path("content").path("parts").size());
            assertEquals("sig", candidate.path("content").path("parts").path(2).path("thoughtSignature").asString(""));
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
     *   A stream that stops mid-answer ends at streamLimit, not never.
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
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write("data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"a\"}]}}]}\n\n"
                    .getBytes(StandardCharsets.UTF_8));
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
            GeminiGateway gateway = new GeminiGateway("test-key", "http://127.0.0.1:" + stub.getAddress().getPort(), "test");
            gateway.streamLimit = Duration.ofMillis(500);

            CompletableFuture<Object> outcome = CompletableFuture.supplyAsync(
                    () -> (Object) gateway.stream("system", List.of(), List.of(), text -> { }))
                    .exceptionally(e -> e);

            Object result = outcome.get(8, TimeUnit.SECONDS);
            // Either an error, or a reply with no finishReason, which ChatManager rejects
            assertTrue(!(result instanceof JsonNode reply)
                    || reply.path("candidates").path(0).path("finishReason").isMissingNode());
        } finally {
            release.countDown();
            stub.stop(0);
        }
    }
}

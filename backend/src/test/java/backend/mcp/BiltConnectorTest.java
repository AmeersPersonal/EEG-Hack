package backend.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import backend.auth.TokenManager;
import backend.gaps.GapLog;

/**
 * ============================================================================
 * @file: BiltConnectorTest
 * @module: mcp
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Runs the MCP client against a loopback stub that answers in both JSON and SSE.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof the concierge can read but not change a member's account.
 * ============================================================================
 */
class BiltConnectorTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * ============================================================================
     * @function: exposesOnlyReadOnlyToolsAndCachesCalls
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One read-only and one write tool: only the former is listed or callable, and a repeated
     *   call hits the server once.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Write actions are blocked and Bilt is not asked twice.
     * ============================================================================
     */
    @Test
    void exposesOnlyReadOnlyToolsAndCachesCalls() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> sent = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> reply(exchange, "application/json",
                "{\"access_token\":\"t\",\"refresh_token\":\"r\",\"expires_in\":900}"));
        server.createContext("/mcp", exchange -> {
            JsonNode request = JSON.readTree(exchange.getRequestBody().readAllBytes());
            String method = request.path("method").asString("");
            if (method.startsWith("notifications/")) {
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
                return;
            }
            if (method.equals("tools/call")) {
                sent.set(request.path("params").path("arguments").toString());
            }
            String result = switch (method) {
                case "tools/list" -> "{\"tools\":[{\"name\":\"get_points\",\"inputSchema\":{\"type\":\"object\",\"required\":[\"status_message\"]},"
                        + "\"annotations\":{\"readOnlyHint\":true}},{\"name\":\"redeem\",\"inputSchema\":{}}]}";
                case "tools/call" -> {
                    calls.incrementAndGet();
                    yield "{\"content\":[{\"type\":\"text\",\"text\":\"1200 points\"}]}";
                }
                default -> "{}";
            };
            String body = "{\"jsonrpc\":\"2.0\",\"id\":" + request.path("id").asLong() + ",\"result\":" + result + "}";
            if (method.equals("tools/call")) {
                reply(exchange, "text/event-stream", "event: message\ndata: " + body + "\n\n");
            } else {
                reply(exchange, "application/json", body);
            }
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            TokenManager tokens = new TokenManager(URI.create(url + "/token"), "client", Clock.systemUTC());
            tokens.exchangeCode("code", "verifier", "http://127.0.0.1:45454/callback");
            BiltConnector bilt = new BiltConnector(tokens, new GapLog(), URI.create(url + "/mcp"), "");

            assertEquals(List.of("get_points"), bilt.listTools().stream().map(BiltConnector.McpTool::name).toList());
            Map<String, String> turnCache = new HashMap<>();
            assertEquals("1200 points", bilt.callTool("get_points", Map.of(), turnCache));
            assertEquals("1200 points", bilt.callTool("get_points", Map.of(), turnCache));
            assertEquals(1, calls.get());
            // A required status line is added for the caller.
            assertEquals("{\"status_message\":\"Looking that up\"}", sent.get());
            assertThrows(ResponseStatusException.class, () -> bilt.callTool("redeem", Map.of(), turnCache));

            // The debug catalog shows both tools: the write tool is withheld with a reason.
            List<BiltConnector.CatalogEntry> catalog = bilt.catalog();
            assertEquals(List.of("get_points", "redeem"), catalog.stream().map(BiltConnector.CatalogEntry::name).toList());
            assertTrue(catalog.get(0).permitted());
            assertEquals(Map.of("readOnlyHint", true), catalog.get(0).annotations());
            assertFalse(catalog.get(1).permitted());
            assertNotNull(catalog.get(1).withheldReason());

            // While sharing, a tool must be read-only and on the share list; a write tool never is.
            BiltConnector sharing = new BiltConnector(tokens, new GapLog(), URI.create(url + "/mcp"), "redeem");
            ReflectionTestUtils.setField(sharing, "sharePasscode", "set");
            ReflectionTestUtils.setField(sharing, "shareTools", "redeem");
            assertEquals(List.of(), sharing.listTools());
            assertEquals(1, calls.get());
        } finally {
            server.stop(0);
        }
    }

    /**
     * ============================================================================
     * @function: reply
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Writes a 200 response with the given content type.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Test helper.
     * ============================================================================
     */
    private static void reply(HttpExchange exchange, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}

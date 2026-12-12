package backend.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import backend.auth.TokenManager;
import backend.gaps.GapLog;

/**
 * ============================================================================
 * @file: BiltSessionExpiryTest
 * @module: mcp
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Runs the MCP client against a loopback stub that can end a session: a request carrying any id
 *   but the live one gets HTTP 404, as MCP Streamable HTTP specifies.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that a member's lookup still works after Bilt times their connection out.
 * ============================================================================
 */
class BiltSessionExpiryTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Every MCP message the stub received, as "method sessionId". */
    private final List<String> seen = new CopyOnWriteArrayList<>();
    private HttpServer stub;
    private BiltConnector bilt;

    private volatile boolean stateful = true;
    private volatile int issued;
    private volatile String live;
    private volatile String notFound = "";
    private volatile String expireOn = "";
    private volatile String failOnce = "";

    /**
     * ============================================================================
     * @function: start
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Stub on an ephemeral loopback port and a signed-in connector pointed at it.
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
        TokenManager tokens = new TokenManager(URI.create(url + "/token"), "client", Clock.systemUTC());
        tokens.exchangeCode("code", "verifier", "http://127.0.0.1/callback");
        bilt = new BiltConnector(tokens, new GapLog(), URI.create(url + "/mcp"), "");
    }

    /**
     * ============================================================================
     * @function: stop
     * @module: mcp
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
     * @function: expiredSessionIsRenewedForAToolCall
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A tools/call answered 404 is repeated once, after a handshake that carries no old id.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The member gets their answer on the first try.
     * ============================================================================
     */
    @Test
    void expiredSessionIsRenewedForAToolCall() {
        assertEquals("1200 points", lookUp());
        seen.clear();
        live = null;

        assertEquals("1200 points", lookUp());
        assertEquals(List.of("tools/call s1", "initialize null", "notifications/initialized s2", "tools/call s2"),
                seen);
    }

    /**
     * ============================================================================
     * @function: expiredSessionIsRenewedForAToolList
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The same for tools/list.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The list of things to look up survives a timeout too.
     * ============================================================================
     */
    @Test
    void expiredSessionIsRenewedForAToolList() {
        expireOn = "tools/list";

        assertEquals(List.of("get_points"), bilt.listTools().stream().map(BiltConnector.McpTool::name).toList());
        assertEquals(List.of("initialize null", "notifications/initialized s1", "tools/list s1",
                "initialize null", "notifications/initialized s2", "tools/list s2"), seen);
    }

    /**
     * ============================================================================
     * @function: secondNotFoundFails
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A request that is 404 in the new session too is sent exactly twice and fails with 502; the
     *   next lookup starts again.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A real outage is reported, without hammering Bilt.
     * ============================================================================
     */
    @ParameterizedTest
    @ValueSource(strings = {"tools/list", "tools/call"})
    void secondNotFoundFails(String method) {
        notFound = method;

        ResponseStatusException error = assertThrows(ResponseStatusException.class, this::lookUp);
        assertEquals(502, error.getStatusCode().value());
        assertEquals("Bilt MCP returned HTTP 404", error.getReason());
        assertEquals(2, count(method));
        assertEquals(2, count("initialize"));

        notFound = "";
        assertEquals("1200 points", lookUp());
    }

    /**
     * ============================================================================
     * @function: notFoundWithoutSessionIsNotRetried
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A server that issues no session id: a 404 is sent once and fails.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Only a timed-out connection is retried.
     * ============================================================================
     */
    @ParameterizedTest
    @ValueSource(strings = {"tools/list", "tools/call"})
    void notFoundWithoutSessionIsNotRetried(String method) {
        stateful = false;
        notFound = method;

        assertThrows(ResponseStatusException.class, this::lookUp);
        assertEquals(1, count(method));
        assertEquals(1, count("initialize"));
    }

    /**
     * ============================================================================
     * @function: retryIsRateLimited
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   With a frozen limiter clock, the 30th permit is spent on the expired call, so the new
     *   handshake is refused with 429 and never reaches the server.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Retrying cannot push a member over Bilt's limit.
     * ============================================================================
     */
    @Test
    void retryIsRateLimited() {
        ReflectionTestUtils.setField(bilt, "limiter", new RateLimiter(() -> 0L));
        // initialize, notifications/initialized, tools/list and 26 tool calls: 29 permits.
        for (int i = 0; i < 26; i++) {
            lookUp();
        }
        live = null;

        ResponseStatusException error = assertThrows(ResponseStatusException.class, this::lookUp);
        assertEquals(429, error.getStatusCode().value());
        assertEquals(30, seen.size());
    }

    /**
     * ============================================================================
     * @function: handshakeNeverCarriesAnOldSession
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A handshake that fails half way leaves a session id behind; the next initialize must not
     *   send it, or an expired one would fail that lookup.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A hiccup while connecting does not cost the member a second failed lookup.
     * ============================================================================
     */
    @Test
    void handshakeNeverCarriesAnOldSession() {
        failOnce = "notifications/initialized";
        assertThrows(ResponseStatusException.class, this::lookUp);
        live = null;
        seen.clear();

        assertEquals("1200 points", lookUp());
        assertEquals(1, Collections.frequency(seen, "initialize null"));
    }

    /**
     * ============================================================================
     * @function: lookUp
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One tool call with an empty turn cache.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One question from the member.
     * ============================================================================
     */
    private String lookUp() {
        return bilt.callTool("get_points", Map.of(), new HashMap<>());
    }

    /**
     * ============================================================================
     * @function: count
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Messages received with the given method, whatever their session.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Test helper.
     * ============================================================================
     */
    private long count(String method) {
        return seen.stream().filter(entry -> entry.startsWith(method + " ")).count();
    }

    /**
     * ============================================================================
     * @function: stub
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Fake token endpoint and MCP server. expireOn ends the session just before the first such
     *   message, notFound always answers 404, failOnce answers 500 once.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend Bilt that can time a connection out on demand.
     * ============================================================================
     */
    private void stub(HttpExchange exchange) throws IOException {
        byte[] request = exchange.getRequestBody().readAllBytes();
        if (exchange.getRequestURI().getPath().equals("/token")) {
            send(exchange, 200, "{\"access_token\":\"t\",\"refresh_token\":\"r\",\"expires_in\":900}");
            return;
        }
        JsonNode rpc = JSON.readTree(request);
        String method = rpc.path("method").asString();
        String session = exchange.getRequestHeaders().getFirst("Mcp-Session-Id");
        seen.add(method + " " + session);
        if (method.equals(expireOn)) {
            expireOn = "";
            live = null;
        }
        if (method.equals(notFound) || (session != null && !session.equals(live))) {
            send(exchange, 404, "");
            return;
        }
        if (method.equals(failOnce)) {
            failOnce = "";
            send(exchange, 500, "");
            return;
        }
        if (!rpc.has("id")) {
            send(exchange, 202, "");
            return;
        }
        String result = switch (method) {
            case "initialize" -> {
                if (stateful) {
                    live = "s" + (++issued);
                    exchange.getResponseHeaders().set("Mcp-Session-Id", live);
                }
                yield "{}";
            }
            case "tools/list" -> "{\"tools\":[{\"name\":\"get_points\",\"inputSchema\":{\"type\":\"object\"},"
                    + "\"annotations\":{\"readOnlyHint\":true}}]}";
            default -> "{\"content\":[{\"type\":\"text\",\"text\":\"1200 points\"}]}";
        };
        send(exchange, 200, "{\"jsonrpc\":\"2.0\",\"id\":" + rpc.path("id").asLong() + ",\"result\":" + result + "}");
    }

    /**
     * ============================================================================
     * @function: send
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Writes a complete JSON response; an empty body is sent with no content.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Test helper.
     * ============================================================================
     */
    private static void send(HttpExchange exchange, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(code, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}

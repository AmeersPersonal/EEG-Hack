package backend.mcp;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import backend.auth.TokenManager;
import backend.gaps.GapLog;

/**
 * ============================================================================
 * @file: BiltConnector
 * @module: mcp
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   MCP Streamable HTTP client (JSON-RPC, JSON or SSE replies). Every request passes the rate
 *   limiter. Exposes only tools annotated readOnlyHint=true or named in bilt.mcp.allowed-tools,
 *   and enforces the same rule on calls, because this is a production member account.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Lets the concierge look things up in a member's Bilt account without changing anything.
 * ============================================================================
 */
@Component
public class BiltConnector {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PROTOCOL_VERSION = "2025-06-18";

    /**
     * ============================================================================
     * @function: McpTool
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A discovered tool: name, description and JSON input schema.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One thing the concierge can look up.
     * ============================================================================
     */
    public record McpTool(String name, String description, Map<String, Object> inputSchema) {
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final TokenManager tokens;
    private final GapLog gaps;
    private final URI endpoint;
    private final Set<String> allowedTools;
    private final RateLimiter limiter = new RateLimiter(System::nanoTime);

    private long generation = -1;
    private boolean initialized;
    private String sessionId;
    private long nextId = 1;
    private List<McpTool> tools;

    /**
     * ============================================================================
     * @function: BiltConnector
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Constructor injection; allowed-tools is an optional comma-separated list.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    public BiltConnector(TokenManager tokens, GapLog gaps,
                         @Value("${bilt.mcp.url}") URI endpoint,
                         @Value("${bilt.mcp.allowed-tools:}") String allowedTools) {
        this.tokens = tokens;
        this.gaps = gaps;
        this.endpoint = endpoint;
        this.allowedTools = Arrays.stream(allowedTools.split(",")).map(String::trim)
                .filter(s -> !s.isEmpty()).collect(Collectors.toSet());
    }

    /**
     * ============================================================================
     * @function: listTools
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Paginated tools/list, filtered to permitted tools and cached until sign-in changes.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Finds out what the concierge may look up.
     * ============================================================================
     */
    public synchronized List<McpTool> listTools() {
        ensureSession();
        if (tools != null) {
            return tools;
        }
        List<McpTool> found = new ArrayList<>();
        int hidden = 0;
        String cursor = null;
        do {
            JsonNode result = rpc("tools/list", cursor == null ? Map.of() : Map.of("cursor", cursor));
            for (JsonNode tool : result.path("tools")) {
                String name = tool.path("name").asString("");
                boolean readOnly = tool.path("annotations").path("readOnlyHint").asBoolean(false);
                if (name.matches("[a-zA-Z0-9_-]{1,64}") && (readOnly || allowedTools.contains(name))) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> schema = JSON.convertValue(tool.path("inputSchema"), Map.class);
                    found.add(new McpTool(name, tool.path("description").asString(""), schema));
                } else {
                    hidden++;
                }
            }
            cursor = result.path("nextCursor").asString(null);
        } while (cursor != null);
        if (hidden > 0) {
            gaps.record("mcp.tools-withheld", "mcp",
                    hidden + " MCP tools are not marked read-only and are withheld from the model.");
        }
        tools = List.copyOf(found);
        return tools;
    }

    /**
     * ============================================================================
     * @function: callTool
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   tools/call for a permitted tool. Identical calls within one turn are served from turnCache.
     *   Returns text content (or structured content) and throws on a tool error.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Fetches the information the member asked about, without asking Bilt twice.
     * ============================================================================
     */
    public synchronized String callTool(String name, Map<String, Object> arguments, Map<String, String> turnCache) {
        if (listTools().stream().noneMatch(t -> t.name().equals(name))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Tool is not permitted: " + name);
        }
        String key = name + " " + JSON.writeValueAsString(new TreeMap<>(arguments));
        String cached = turnCache.get(key);
        if (cached != null) {
            return cached;
        }
        JsonNode result = rpc("tools/call", Map.of("name", name, "arguments", arguments));
        StringBuilder text = new StringBuilder();
        for (JsonNode block : result.path("content")) {
            if ("text".equals(block.path("type").asString(""))) {
                text.append(block.path("text").asString("")).append('\n');
            }
        }
        if (text.isEmpty() && result.has("structuredContent")) {
            text.append(result.path("structuredContent").toString());
        }
        if (result.path("isError").asBoolean(false)) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Bilt tool error: " + text);
        }
        String output = text.toString().strip();
        turnCache.put(key, output);
        return output;
    }

    /**
     * ============================================================================
     * @function: ensureSession
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Drops state if the sign-in generation changed, then runs initialize + notifications/initialized.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Opens a fresh, private connection for the signed-in member.
     * ============================================================================
     */
    private void ensureSession() {
        if (generation != tokens.generation()) {
            generation = tokens.generation();
            reset();
        }
        if (!initialized) {
            rpc("initialize", Map.of("protocolVersion", PROTOCOL_VERSION, "capabilities", Map.of(),
                    "clientInfo", Map.of("name", "eeg-hack-concierge", "version", "0.1.0")));
            send(Map.of("jsonrpc", "2.0", "method", "notifications/initialized"), null);
            initialized = true;
        }
    }

    /**
     * ============================================================================
     * @function: reset
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Forgets the MCP session and tool list.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Starts over cleanly.
     * ============================================================================
     */
    private void reset() {
        initialized = false;
        sessionId = null;
        tools = null;
    }

    /**
     * ============================================================================
     * @function: rpc
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One JSON-RPC request; returns "result" or throws 502 with the server's error message.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One question to Bilt.
     * ============================================================================
     */
    private JsonNode rpc(String method, Map<String, ?> params) {
        long id = nextId++;
        JsonNode reply = send(Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params), id);
        if (reply.has("error")) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Bilt MCP error: " + reply.path("error").path("message").asString("unknown"));
        }
        return reply.path("result");
    }

    /**
     * ============================================================================
     * @function: send
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Rate-limited POST with bearer token. 429 when limited; a 404 drops the session for next time.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The only door to Bilt member data.
     * ============================================================================
     */
    private JsonNode send(Map<String, ?> message, Long id) {
        String token = tokens.accessToken();
        if (!limiter.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Bilt call limit reached; retry shortly.");
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .header("MCP-Protocol-Version", PROTOCOL_VERSION)
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(message)));
        if (sessionId != null) {
            request.header("Mcp-Session-Id", sessionId);
        }
        try {
            HttpResponse<Stream<String>> response = http.send(request.build(), HttpResponse.BodyHandlers.ofLines());
            try (Stream<String> lines = response.body()) {
                if (response.statusCode() >= 300) {
                    if (response.statusCode() == 404) {
                        reset();
                    }
                    throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                            "Bilt MCP returned HTTP " + response.statusCode());
                }
                response.headers().firstValue("Mcp-Session-Id").ifPresent(value -> sessionId = value);
                if (id == null) {
                    return JSON.createObjectNode();
                }
                String type = response.headers().firstValue("Content-Type").orElse("");
                if (!type.startsWith("text/event-stream")) {
                    return JSON.readTree(lines.collect(Collectors.joining("\n")));
                }
                return readEventStream(lines.iterator(), id);
            }
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not reach Bilt MCP.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Interrupted.", e);
        }
    }

    /**
     * ============================================================================
     * @function: readEventStream
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Returns the first SSE event whose JSON-RPC id matches; skips notifications.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Picks out the answer from a stream of messages.
     * ============================================================================
     */
    private static JsonNode readEventStream(Iterator<String> lines, long id) {
        StringBuilder data = new StringBuilder();
        while (true) {
            boolean more = lines.hasNext();
            String line = more ? lines.next() : "";
            if (line.startsWith("data:")) {
                data.append(line.substring(5).stripLeading()).append('\n');
            } else if (line.isEmpty() && !data.isEmpty()) {
                JsonNode event = JSON.readTree(data.toString());
                if (event.path("id").asLong(-1) == id && !event.has("method")) {
                    return event;
                }
                data.setLength(0);
            }
            if (!more) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Bilt MCP stream ended without a reply.");
            }
        }
    }
}

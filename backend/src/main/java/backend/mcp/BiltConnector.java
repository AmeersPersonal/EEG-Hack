package backend.mcp;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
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

import tools.jackson.core.JacksonException;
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
    private static final String UNREADABLE = "Bilt MCP sent an unreadable reply.";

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

    /**
     * ============================================================================
     * @function: CatalogEntry
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One tool exactly as Bilt's tools/list described it (name, description, input schema,
     *   annotations), plus whether this connector permits it and, if not, why. Metadata only.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One thing Bilt's server offers, and whether the concierge is allowed to use it.
     * ============================================================================
     */
    public record CatalogEntry(String name, String description, Map<String, Object> inputSchema,
                               Map<String, Object> annotations, boolean permitted, String withheldReason) {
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
    private List<CatalogEntry> catalog;

    @Value("${app.share.passcode:}")
    private String sharePasscode = "";

    @Value("${app.public-demo:false}")
    private boolean publicDemo;

    @Value("${app.share.tools:}")
    private String shareTools = "";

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
     *   The permitted subset of catalog(), cached until sign-in changes.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Finds out what the concierge may look up.
     * ============================================================================
     */
    public synchronized List<McpTool> listTools() {
        if (tools == null || generation != tokens.generation()) {
            tools = catalog().stream().filter(CatalogEntry::permitted)
                    .map(e -> new McpTool(e.name(), e.description(), e.inputSchema())).toList();
        }
        return tools;
    }

    /**
     * ============================================================================
     * @function: catalog
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Paginated tools/list: every tool Bilt advertises, permitted or not, cached until sign-in
     *   changes. A tool is permitted when its name is a valid model function name and it is
     *   annotated readOnlyHint=true or listed in bilt.mcp.allowed-tools. While a share passcode
     *   is set it must be both readOnlyHint=true and listed in app.share.tools. Records gap
     *   mcp.tools-withheld when any are not. Uses the rate limiter like every other call.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The full menu of what Bilt's server offers, so the team can see what exists.
     * ============================================================================
     */
    public synchronized List<CatalogEntry> catalog() {
        ensureSession();
        if (catalog != null) {
            return catalog;
        }
        boolean sharing = publicDemo || !sharePasscode.isBlank();
        Set<String> shared = Arrays.stream(shareTools.split(",")).map(String::trim).collect(Collectors.toSet());
        List<CatalogEntry> found = new ArrayList<>();
        int hidden = 0;
        String cursor = null;
        do {
            JsonNode result = rpcInSession("tools/list", cursor == null ? Map.of() : Map.of("cursor", cursor));
            for (JsonNode tool : result.path("tools")) {
                String name = tool.path("name").asString("");
                boolean readOnly = tool.path("annotations").path("readOnlyHint").asBoolean(false);
                String reason = !name.matches("[a-zA-Z0-9_-]{1,64}") ? "name is not a valid function name"
                        : sharing && !(readOnly && shared.contains(name)) ? "not shared with visitors (app.share.tools)"
                        : readOnly || allowedTools.contains(name) ? null
                        : "not annotated readOnlyHint=true and not in BILT_MCP_ALLOWED_TOOLS";
                if (reason != null) {
                    hidden++;
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> schema = JSON.convertValue(tool.path("inputSchema"), Map.class);
                @SuppressWarnings("unchecked")
                Map<String, Object> annotations = tool.has("annotations")
                        ? JSON.convertValue(tool.path("annotations"), Map.class) : Map.of();
                found.add(new CatalogEntry(name, tool.path("description").asString(""), schema, annotations,
                        reason == null, reason));
            }
            cursor = result.path("nextCursor").asString(null);
        } while (cursor != null);
        if (hidden > 0) {
            gaps.record("mcp.tools-withheld", "mcp",
                    hidden + " MCP tools are not marked read-only and are withheld from the model.");
        }
        catalog = List.copyOf(found);
        return catalog;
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
        McpTool tool = listTools().stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow(
                () -> new ResponseStatusException(HttpStatus.FORBIDDEN, "Tool is not permitted: " + name));
        String key = name + " " + JSON.writeValueAsString(new TreeMap<>(arguments));
        String cached = turnCache.get(key);
        if (cached != null) {
            return cached;
        }
        JsonNode result = rpcInSession("tools/call",
                Map.of("name", name, "arguments", withStatus(tool, arguments)));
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
     * @function: withStatus
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Bilt's schemas can require status_message(s), a progress line meant for a UI. Adds one when
     *   the tool requires it and the caller left it out; a list if the schema says array.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Searches don't fail over a missing label.
     * ============================================================================
     */
    private static Map<String, Object> withStatus(McpTool tool, Map<String, Object> arguments) {
        Map<String, Object> filled = new LinkedHashMap<>(arguments);
        Map<?, ?> schema = tool.inputSchema() == null ? Map.of() : tool.inputSchema();
        if (schema.get("required") instanceof List<?> required) {
            for (String key : new String[] {"status_message", "status_messages"}) {
                if (required.contains(key)) {
                    boolean list = schema.get("properties") instanceof Map<?, ?> properties
                            && properties.get(key) instanceof Map<?, ?> property && "array".equals(property.get("type"));
                    filled.putIfAbsent(key, list ? List.of("Looking that up") : "Looking that up");
                }
            }
        }
        return filled;
    }

    /**
     * ============================================================================
     * @function: ensureSession
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Drops state if the sign-in generation changed, then runs initialize + notifications/initialized.
     *   initialize never carries a session id, even one left by a handshake that failed half way.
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
            sessionId = null;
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
        catalog = null;
    }

    /**
     * ============================================================================
     * @function: rpcInSession
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   rpc() that survives an expired session. If a request that carried Mcp-Session-Id gets 404,
     *   which MCP Streamable HTTP defines as session gone and request not processed, it runs the
     *   handshake again and sends the request once more. A second failure propagates. Every message
     *   of the retry passes the rate limiter.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   If Bilt has timed the connection out, reconnects and asks again, so the member never notices.
     * ============================================================================
     */
    private JsonNode rpcInSession(String method, Map<String, ?> params) {
        boolean carriedSession = sessionId != null;
        try {
            return rpc(method, params);
        } catch (ResponseStatusException e) {
            // Only a 404 makes send() drop an initialized session.
            if (!carriedSession || initialized) {
                throw e;
            }
            ensureSession();
            return rpc(method, params);
        }
    }

    /**
     * ============================================================================
     * @function: rpc
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One JSON-RPC request; returns "result" or throws 502 with the server's error message. A reply
     *   with neither (empty body, other JSON) is unreadable, not an empty answer.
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
        if (!reply.has("result")) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, UNREADABLE);
        }
        return reply.path("result");
    }

    /**
     * ============================================================================
     * @function: send
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Rate-limited POST with bearer token. 429 when limited; a 404 drops the session (see
     *   rpcInSession).
     *   A non-JSON reply or a connection lost mid-response is a 502 whose reason holds none of the body.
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
        } catch (UncheckedIOException | JacksonException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, UNREADABLE, e);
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

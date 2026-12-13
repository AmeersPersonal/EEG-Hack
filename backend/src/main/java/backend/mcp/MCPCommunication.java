package backend.mcp;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import backend.auth.TokenManager;
import backend.demo.DemoData;
import backend.gaps.GapLog;

/**
 * ============================================================================
 * @file: MCPCommunication
 * @module: mcp
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   One door to both tool sources: Bilt Member MCP (BiltConnector, real account) and the SIMULATED
 *   LAVA mock (DemoData, runs lava-mock code in-process, not over the MCP protocol). Takes in each
 *   source's reply and returns it in one Result shape.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   The concierge asks one place, and always knows whether an answer is real or made-up.
 * ============================================================================
 */
@Component
public class MCPCommunication {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * ============================================================================
     * @function: Source
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Where a result came from.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Real Bilt account or LAVA demo.
     * ============================================================================
     */
    public enum Source {
        BILT, LAVA_MOCK
    }

    /**
     * ============================================================================
     * @function: Result
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Standard reply. ok=true carries data (parsed JSON, or text); ok=false carries error.
     *   simulated is true for every LAVA mock result.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Every answer looks the same, with its source and whether it is real.
     * ============================================================================
     */
    public record Result(Source source, String tool, boolean simulated, boolean ok, Object data, String error,
                         Instant retrievedAt) {
    }

    /**
     * ============================================================================
     * @function: Toolbox
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The tools available now. biltUnreachable is true when the member was signed in but the Bilt
     *   tools could not be listed, so only the mock tools are in the list.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   What can be looked up, and whether the Bilt account is temporarily out of reach.
     * ============================================================================
     */
    public record Toolbox(List<BiltConnector.McpTool> tools, boolean biltUnreachable) {
    }

    private final BiltConnector bilt;
    private final TokenManager tokens;
    private final DemoData lava;
    private final GapLog gaps;

    /**
     * ============================================================================
     * @function: MCPCommunication
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Constructor injection.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    public MCPCommunication(BiltConnector bilt, TokenManager tokens, DemoData lava, GapLog gaps) {
        this.bilt = bilt;
        this.tokens = tokens;
        this.lava = lava;
        this.gaps = gaps;
    }

    /**
     * ============================================================================
     * @function: tools
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Bilt tools when signed in, plus the LAVA mock tools. Never throws for a Bilt failure (down,
     *   HTTP error, rate limit, unreadable reply, rejected sign-in): it returns the mock tools,
     *   flags biltUnreachable and records gap mcp.tools-unavailable.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   What can be looked up right now. A Bilt outage does not take the concierge down.
     * ============================================================================
     */
    public Toolbox tools() {
        List<BiltConnector.McpTool> tools = new ArrayList<>();
        boolean unreachable = false;
        if (tokens.signedIn()) {
            try {
                tools.addAll(bilt.listTools());
            } catch (RuntimeException e) {
                // Broad on purpose: an unexpected tool schema, say, must not fail the chat either.
                unreachable = true;
                gaps.record("mcp.tools-unavailable", "mcp",
                        "Bilt MCP tools could not be listed; the chat answered without them.");
            }
        }
        tools.addAll(lava.tools());
        return new Toolbox(List.copyOf(tools), unreachable);
    }

    /**
     * ============================================================================
     * @function: biltSignedIn
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   True when a Bilt member is signed in, so callers can skip Bilt calls (and their rate-limit
     *   budget) when nobody is. No network.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Is there a real Bilt account to look things up in?
     * ============================================================================
     */
    public boolean biltSignedIn() {
        return tokens.signedIn();
    }

    /**
     * ============================================================================
     * @function: call
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Routes by tool name and normalizes the reply. Failures come back as ok=false and are logged
     *   as gaps instead of being thrown.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Looks something up, and says so honestly when it cannot.
     * ============================================================================
     */
    public Result call(String tool, Map<String, Object> arguments, Map<String, String> turnCache) {
        boolean mock = lava.has(tool);
        Source source = mock ? Source.LAVA_MOCK : Source.BILT;
        try {
            String raw = mock ? lava.call(tool, arguments) : bilt.callTool(tool, arguments, turnCache);
            return mock ? fromLava(tool, raw)
                    : new Result(source, tool, false, true, parse(raw), null, Instant.now());
        } catch (ResponseStatusException e) {
            gaps.record("mcp.call-failed." + tool, "mcp", "A tool call failed: " + tool);
            return new Result(source, tool, mock, false, null, String.valueOf(e.getReason()), Instant.now());
        }
    }

    /**
     * ============================================================================
     * @function: fromLava
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Unwraps the lava-mock envelope: status=error becomes ok=false; status and data_notice are
     *   replaced by the Result fields, except states such as not_linked, which stay in data.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Puts demo answers in the standard shape.
     * ============================================================================
     */
    private static Result fromLava(String tool, String raw) {
        @SuppressWarnings("unchecked")
        Map<String, Object> body = new LinkedHashMap<>(JSON.readValue(raw, Map.class));
        body.remove("data_notice");
        if ("error".equals(body.get("status"))) {
            return new Result(Source.LAVA_MOCK, tool, true, false, null,
                    body.get("reason") + ": " + body.get("message"), Instant.now());
        }
        body.remove("status", "ok");
        return new Result(Source.LAVA_MOCK, tool, true, true, body, null, Instant.now());
    }

    /**
     * ============================================================================
     * @function: parse
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   JSON objects and arrays become structured data; anything else stays text.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Plumbing.
     * ============================================================================
     */
    private static Object parse(String raw) {
        if (raw.startsWith("{") || raw.startsWith("[")) {
            try {
                return JSON.readValue(raw, Object.class);
            } catch (JacksonException e) {
                return raw;
            }
        }
        return raw;
    }
}

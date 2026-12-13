package backend.mcp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ============================================================================
 * @file: McpDebugController
 * @module: mcp
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Developer endpoint that shows the Bilt MCP tool catalog. Returns tool metadata only (names,
 *   descriptions, input schemas, annotations), never member data, and calls no tool. Reachable
 *   from loopback only (LocalOnlyFilter). Turn off with BILT_MCP_DEBUG_ENDPOINT=false.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Lets the team see exactly what Bilt's server can do, so features are built on real tools.
 * ============================================================================
 */
@RestController
@ConditionalOnProperty(name = "bilt.mcp.debug-endpoint", havingValue = "true", matchIfMissing = true)
public class McpDebugController {

    private final BiltConnector bilt;

    /**
     * ============================================================================
     * @function: McpDebugController
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Constructor injection.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    public McpDebugController(BiltConnector bilt) {
        this.bilt = bilt;
    }

    /**
     * ============================================================================
     * @function: tools
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /mcp/tools. 401 when signed out (from TokenManager). Otherwise counts, then the
     *   permitted tools (what the model sees) and the withheld tools with a reason each.
     *   Uses 1-2 rate-limited MCP requests on first load per sign-in, then the cache.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Lists what Bilt offers and which parts the concierge is allowed to use.
     * ============================================================================
     */
    @GetMapping("/mcp/tools")
    public Map<String, Object> tools() {
        List<BiltConnector.CatalogEntry> all = bilt.catalog();
        List<BiltConnector.CatalogEntry> permitted = all.stream().filter(BiltConnector.CatalogEntry::permitted).toList();
        List<BiltConnector.CatalogEntry> withheld = all.stream().filter(e -> !e.permitted()).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", all.size());
        out.put("permittedCount", permitted.size());
        out.put("withheldCount", withheld.size());
        out.put("permitted", permitted);
        out.put("withheld", withheld);
        return out;
    }
}

package backend.demo;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.json.JsonMapper;

import com.example.lavamock.DataPaths;
import com.example.lavamock.LavaService;

import backend.mcp.BiltConnector;

/**
 * ============================================================================
 * @file: DemoData
 * @module: demo
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Opens the SIMULATED mock-data stores (lava-mock sources) on first use and serializes access.
 *   Also offers the read-only lookups to the chat as tools prefixed sim_lava_.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   The demo members, fans, team points and perks. All fictional.
 * ============================================================================
 */
@Component
public class DemoData {

    private static final Logger log = LoggerFactory.getLogger(DemoData.class);
    private static final String PREFIX = "sim_lava_";

    /**
     * ============================================================================
     * @function: ReadTool
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A chat tool and the lookup it runs.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One thing the concierge can look up in the demo data.
     * ============================================================================
     */
    private record ReadTool(BiltConnector.McpTool spec,
                            Function<Map<String, Object>, Function<LavaService, Map<String, Object>>> call) {
    }

    private final boolean enabled;
    private final String directory;
    private final Map<String, ReadTool> tools = new LinkedHashMap<>();
    private LavaService service;

    /**
     * ============================================================================
     * @function: DemoData
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Registers the chat tools. No files are touched until first use.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Sets up the demo lookups.
     * ============================================================================
     */
    public DemoData(@Value("${demo.data.enabled:false}") boolean enabled,
                    @Value("${demo.data.dir:}") String directory) {
        this.enabled = enabled;
        this.directory = directory;
        add("get_linked_fan", "Which demo LAVA fan a demo Bilt member (BLT-1001 to BLT-1004) has linked.",
                List.of("bilt_member_id"), a -> s -> s.getLinkedFan(text(a, "bilt_member_id")));
        add("get_fan_profile", "A demo LAVA fan's (LVA-2001 to LVA-2004) tier, seat, check-ins, games and offers.",
                List.of("lava_fan_id"), a -> s -> s.getFanProfile(text(a, "lava_fan_id")));
        add("get_team_offers", "Perks a demo team offers, e.g. Miami Heat.",
                List.of("team"), a -> s -> s.getTeamOffers(text(a, "team")));
        add("get_team_points", "A demo fan's team points balance, tier and recent activity.",
                List.of("lava_fan_id"), a -> s -> s.teamPoints().getTeamPoints(text(a, "lava_fan_id")));
        add("get_rewards_catalog", "Which team rewards a demo fan can afford.",
                List.of("lava_fan_id"), a -> s -> s.teamPoints().getRewardsCatalog(text(a, "lava_fan_id")));
        add("preview_exchange", "Bilt Points a demo fan would get for team_points. Changes nothing.",
                List.of("lava_fan_id", "team_points"),
                a -> s -> s.teamPoints().previewExchange(text(a, "lava_fan_id"), whole(a, "team_points")));
    }

    /**
     * ============================================================================
     * @function: run
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Runs one operation on the mock stores. 503 if demo data is off, 500 if the files are unreadable.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Reads or updates the demo data.
     * ============================================================================
     */
    public synchronized Map<String, Object> run(Function<LavaService, Map<String, Object>> operation) {
        if (!enabled) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Demo data is turned off.");
        }
        try {
            if (service == null) {
                DataPaths paths = directory.isBlank() ? DataPaths.resolve()
                        : DataPaths.inDirectory(Path.of(directory));
                service = LavaService.open(paths, JsonMapper.builder().build());
            }
            return operation.apply(service);
        } catch (ResponseStatusException e) {
            throw e;
        } catch (RuntimeException e) {
            log.error("SIMULATED demo data failed", e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Demo data error. Delete mock-data/bilt_identity.db and lava_fans.local.json, then restart.", e);
        }
    }

    /**
     * ============================================================================
     * @function: tools
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Chat tool declarations; empty when demo data is off.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   What the concierge may look up in the demo.
     * ============================================================================
     */
    public List<BiltConnector.McpTool> tools() {
        return enabled ? tools.values().stream().map(ReadTool::spec).toList() : List.of();
    }

    /**
     * ============================================================================
     * @function: has
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   True if the name is one of these tools.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Routes a lookup to the demo data.
     * ============================================================================
     */
    public boolean has(String name) {
        return enabled && tools.containsKey(name);
    }

    /**
     * ============================================================================
     * @function: call
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Runs a chat tool and returns its JSON result. 400 for missing or bad arguments.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Answers a lookup with simulated data.
     * ============================================================================
     */
    public String call(String name, Map<String, Object> arguments) {
        return JsonMapper.builder().build().writeValueAsString(run(tools.get(name).call().apply(arguments)));
    }

    /**
     * ============================================================================
     * @function: add
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Builds a declaration with a JSON Schema whose arguments are all required.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Plumbing.
     * ============================================================================
     */
    private void add(String name, String description, List<String> arguments,
                     Function<Map<String, Object>, Function<LavaService, Map<String, Object>>> call) {
        Map<String, Object> properties = new LinkedHashMap<>();
        arguments.forEach(a -> properties.put(a, Map.of("type", a.equals("team_points") ? "integer" : "string")));
        tools.put(PREFIX + name, new ReadTool(new BiltConnector.McpTool(PREFIX + name,
                "SIMULATED demo data. " + description,
                Map.of("type", "object", "properties", properties, "required", arguments)), call));
    }

    /**
     * ============================================================================
     * @function: text
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Required string argument; 400 if missing or blank.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Checks the request.
     * ============================================================================
     */
    static String text(Map<String, Object> arguments, String key) {
        Object value = arguments.get(key);
        if (value == null || value.toString().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, key + " is required");
        }
        return value.toString().trim();
    }

    /**
     * ============================================================================
     * @function: whole
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Required whole-number argument; 400 otherwise.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Points are whole numbers.
     * ============================================================================
     */
    private static long whole(Map<String, Object> arguments, String key) {
        try {
            return new java.math.BigDecimal(text(arguments, key)).longValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, key + " must be a whole number");
        }
    }
}

package backend.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.example.lavamock.DataPaths;

/**
 * ============================================================================
 * @file: MemberSummaryToolTest
 * @module: demo
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Calls the sim_lava_member_summary chat tool over temp copies of the seeds. No network.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that the concierge can get a demo member's whole picture in one lookup.
 * ============================================================================
 */
class MemberSummaryToolTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir
    Path tmp;

    private DemoData data;

    /**
     * ============================================================================
     * @function: setUp
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Copies the seeds into the temp directory.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A throwaway copy of the demo data for each test.
     * ============================================================================
     */
    @BeforeEach
    void setUp() throws Exception {
        for (String file : new String[] {DataPaths.SQL_FILE, DataPaths.JSON_FILE}) {
            Files.copy(Path.of("..", "mock-data", file), tmp.resolve(file));
        }
        data = new DemoData(true, tmp.toString());
    }

    /**
     * ============================================================================
     * @function: biltIdResolvesToLinkedFanWithEveryPart
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   BLT-1001 is offered as a tool, resolves to its linked fan, and carries every part with one
     *   top-level data_notice and no per-part notices.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One lookup answers "who am I, what do I have, what can I get".
     * ============================================================================
     */
    @Test
    void biltIdResolvesToLinkedFanWithEveryPart() {
        assertTrue(data.has("sim_lava_member_summary"));
        JsonNode out = JSON.readTree(data.call("sim_lava_member_summary", Map.of("demo_id", "BLT-1001")));
        assertEquals("ok", out.path("status").asString());
        assertTrue(out.path("lava_fan_id").asString().startsWith("LVA-"));
        assertTrue(out.has("data_notice"));
        for (String key : new String[] {"linked_fan", "fan_profile", "team_points", "rewards_catalog",
                "team_offers", "partner_earnings"}) {
            assertTrue(out.has(key), key);
            assertFalse(out.path(key).has("data_notice"), key);
        }
    }

    /**
     * ============================================================================
     * @function: unknownIdReturnsTheLookupError
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   An unknown BLT- id returns the linked-fan error envelope unchanged.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A wrong demo id gets a clear "not found", not made-up data.
     * ============================================================================
     */
    @Test
    void unknownIdReturnsTheLookupError() {
        JsonNode out = JSON.readTree(data.call("sim_lava_member_summary", Map.of("demo_id", "BLT-9999")));
        assertEquals("error", out.path("status").asString());
        assertEquals("member_not_found", out.path("reason").asString());
    }
}

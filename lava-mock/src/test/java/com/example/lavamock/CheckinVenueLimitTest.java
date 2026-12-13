/*
 * SIMULATED / MOCK DATA: fictional people, example.com emails, no real credentials.
 * Venue length limit of the record_checkin tool.
 */
package com.example.lavamock;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * ============================================================================
 * @file: CheckinVenueLimitTest
 * @module: lava-mock
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Calls the real record_checkin handler on temp copies of the seeds: the venue limit,
 *   the error envelope and that a rejected call leaves the working JSON untouched.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that oversized venue text is refused and never stored in a fan's records.
 * ============================================================================
 */
class CheckinVenueLimitTest {

    @TempDir
    Path tmp;

    private SyncToolSpecification recordCheckin;

    /**
     * ============================================================================
     * @function: setUp
     * @module: lava-mock
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Copies the seeds into the temp directory and picks the record_checkin tool.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A throwaway copy of the demo data for each test.
     * ============================================================================
     */
    @BeforeEach
    void setUp() throws Exception {
        Path seeds = Path.of("..", "mock-data");
        for (String file : new String[] {DataPaths.SQL_FILE, DataPaths.JSON_FILE}) {
            Files.copy(seeds.resolve(file), tmp.resolve(file));
        }
        JsonMapper jackson = JsonMapper.builder().build();
        LavaService service = LavaService.open(DataPaths.inDirectory(tmp), jackson);
        recordCheckin = LavaMockServer.toolSpecs(service, new JacksonMcpJsonMapper(jackson), jackson).stream()
                .filter(t -> t.tool().name().equals("record_checkin"))
                .findFirst().orElseThrow();
    }

    /**
     * ============================================================================
     * @function: venueOverTheLimitIsRejectedAndNotSaved
     * @module: lava-mock
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   201 and 200,000 characters give status error, reason invalid_venue and isError;
     *   the working JSON is byte for byte unchanged.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Huge venue text is refused and nothing is written.
     * ============================================================================
     */
    @Test
    void venueOverTheLimitIsRejectedAndNotSaved() throws Exception {
        Path working = tmp.resolve(DataPaths.JSON_LOCAL_FILE);
        String before = Files.readString(working);

        for (int length : new int[] {201, 200_000}) {
            CallToolResult result = call("a".repeat(length));
            Map<?, ?> body = (Map<?, ?>) result.structuredContent();

            assertEquals("error", body.get("status"), length + " characters");
            assertEquals("invalid_venue", body.get("reason"));
            assertEquals(true, result.isError());
        }

        assertEquals(before, Files.readString(working));
    }

    /**
     * ============================================================================
     * @function: venueAtTheLimitIsAccepted
     * @module: lava-mock
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Exactly 200 characters is accepted; surrounding spaces do not count toward the limit.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Real venue names, up to the limit, still check in.
     * ============================================================================
     */
    @Test
    void venueAtTheLimitIsAccepted() {
        String venue = "a".repeat(200);

        for (String sent : new String[] {venue, "  " + venue + "  "}) {
            Map<?, ?> body = (Map<?, ?>) call(sent).structuredContent();

            assertEquals("ok", body.get("status"));
            assertEquals(venue, ((Map<?, ?>) body.get("checkin")).get("venue"));
        }
    }

    /**
     * ============================================================================
     * @function: call
     * @module: lava-mock
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Runs record_checkin for LVA-2001 with the given venue.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One demo check-in.
     * ============================================================================
     */
    private CallToolResult call(String venue) {
        return recordCheckin.callHandler().apply(null, CallToolRequest.builder("record_checkin")
                .arguments(Map.of("lava_fan_id", "LVA-2001", "venue", venue)).build());
    }
}

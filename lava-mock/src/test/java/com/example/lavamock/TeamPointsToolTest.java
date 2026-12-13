/*
 * SIMULATED / MOCK DATA: fictional people, example.com emails, no real credentials.
 * Team points tools for all 4 demo users, and the seed data behind them.
 * Team currencies are MADE UP.
 *
 *   cd lava-mock && ./mvnw test
 *
 * Works on temp copies of mock-data/, with a fixed Clock, so results don't depend on today's date.
 */
package com.example.lavamock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.example.lavamock.LoyaltyDocs.LedgerEntry;
import com.example.lavamock.LoyaltyDocs.TeamPoints;

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import tools.jackson.databind.json.JsonMapper;

class TeamPointsToolTest {

    @TempDir
    Path tmp;

    private final JsonMapper jackson = JsonMapper.builder().build();
    private Map<String, SyncToolSpecification> tools;
    private LavaService service;

    @BeforeEach
    void setUp() throws Exception {
        Path repoData = findRepoMockData();
        Files.copy(repoData.resolve(DataPaths.SQL_FILE), tmp.resolve(DataPaths.SQL_FILE));
        Files.copy(repoData.resolve(DataPaths.JSON_FILE), tmp.resolve(DataPaths.JSON_FILE));
        use(LavaService.open(DataPaths.inDirectory(tmp), jackson));
    }

    // ------------------------------------------------------------------ the 4 tools x 4 users

    @Test
    void getTeamPointsForAllFourUsers() {
        // fan, currency, balance, tier, next tier (null = top tier), points to next tier
        Object[][] expected = {
                {"LVA-2001", "HeatPoints", 23750L, "Inferno", null, 0L},
                {"LVA-2002", "MavsPoints", 12032L, "Lone Star", null, 0L},
                {"LVA-2003", "KnicksPoints", 6317L, "Garden Regular", "Garden Icon", 12583L},
                {"LVA-2004", "LakersPoints", 2400L, "Sixth Man", "Starting Five", 600L}};
        for (Object[] e : expected) {
            Map<String, Object> r = call("get_team_points", Map.of("lava_fan_id", e[0]));
            assertEquals("ok", r.get("status"));
            assertEquals(e[1], r.get("currency"));
            assertEquals(e[2], num(r, "balance"));
            assertEquals(e[3], r.get("tier"));
            Map<?, ?> next = (Map<?, ?>) r.get("next_tier");
            if (e[4] == null) {
                assertNull(next, e[0] + " is at the top tier");
            } else {
                assertEquals(e[4], next.get("tier"));
                assertEquals(e[5], ((Number) next.get("points_to_go")).longValue());
            }
            List<?> recent = (List<?>) r.get("recent_ledger");
            assertEquals(Math.min(5, ((Number) r.get("ledger_entries_total")).intValue()), recent.size());
            assertNotNull(((Map<?, ?>) r.get("earn_rules")).get("points_per_dollar"));
        }
        // Newest first, and same-second entries keep their order (newest one first).
        Map<?, ?> knicksNewest = (Map<?, ?>) ((List<?>) call("get_team_points", Map.of("lava_fan_id", "LVA-2003"))
                .get("recent_ledger")).get(0);
        assertEquals("Streak bonus: 4 home games in a row", knicksNewest.get("reason"));
        // The long-streak fan carries the extra streak field. The others don't.
        assertEquals(4, ((Number) ((Map<?, ?>) call("get_team_points", Map.of("lava_fan_id", "LVA-2003"))
                .get("streak")).get("current_home_games")).intValue());
        assertNull(call("get_team_points", Map.of("lava_fan_id", "LVA-2001")).get("streak"));
        assertEquals("fan_not_found", call("get_team_points", Map.of("lava_fan_id", "LVA-9999")).get("reason"));
    }

    @Test
    void getRewardsCatalogForAllFourUsers() {
        // fan, affordable count, needs-more count, closest reward, points short
        Object[][] expected = {
                {"LVA-2001", 3, 1, "MIA-RW-04", 1250L}, // close to the courtside upgrade
                {"LVA-2002", 3, 1, "DAL-RW-04", 2968L},
                {"LVA-2003", 2, 2, "NYK-RW-03", 1683L},
                {"LVA-2004", 2, 1, "LAL-RW-03", 1600L}};
        for (Object[] e : expected) {
            Map<String, Object> r = call("get_rewards_catalog", Map.of("lava_fan_id", e[0]));
            assertEquals("ok", r.get("status"));
            assertEquals(e[1], ((List<?>) r.get("affordable_now")).size(), e[0] + " affordable");
            assertEquals(e[2], ((List<?>) r.get("needs_more_points")).size(), e[0] + " needs more");
            Map<?, ?> closest = (Map<?, ?>) r.get("closest_reward");
            assertEquals(e[3], closest.get("reward_id"));
            assertEquals(e[4], ((Number) closest.get("points_short")).longValue());
        }
    }

    // ------------------------------------------------------------------ seed consistency

    @Test
    void seedsAreConsistentAcrossSqlAndJson() {
        IdentityStore db = service.identityStore();
        FanDocumentStore fans = new FanDocumentStore(tmp.resolve(DataPaths.JSON_LOCAL_FILE),
                tmp.resolve(DataPaths.JSON_FILE), jackson);
        Set<String> currencies = new HashSet<>();
        for (Map<String, Object> fan : db.query("SELECT lava_fan_id, team FROM lava_fans")) {
            String id = (String) fan.get("lava_fan_id");
            String team = (String) fan.get("team");
            Map<String, Object> program = db.findTeamProgram(team).orElseThrow(() -> new AssertionError("no program " + team));
            Map<String, Object> doc = fans.find(id).orElseThrow();
            TeamPoints points = LoyaltyDocs.points(jackson, doc);
            List<LedgerEntry> ledger = LoyaltyDocs.ledger(jackson, doc);

            assertEquals(program.get("currency_name"), points.currency(), id);
            assertTrue(currencies.add(points.currency()), "one currency per team");
            assertTrue(ledger.size() >= 4 && ledger.size() <= 8, id + " has 4-8 ledger entries");
            int rewards = LoyaltyDocs.rewards(jackson, doc).size();
            assertTrue(rewards >= 3 && rewards <= 4, id + " has 3-4 rewards");

            long sum = 0, earned = 0;
            for (LedgerEntry e : ledger) {
                sum += e.amount();
                if (LedgerEntry.EARN.equals(e.type())) {
                    assertTrue(e.amount() > 0, id + " earn > 0");
                    earned += e.amount();
                } else {
                    assertTrue(e.amount() < 0, id + " redeem < 0");
                }
            }
            assertEquals(points.balance(), sum, id + " balance = sum of ledger");
            assertTrue(points.lifetimeEarned() >= earned, id + " lifetime >= earned in ledger");

            String expectedTier = null;
            for (Map<String, Object> t : db.loyaltyTiers(team)) {
                if (((Number) t.get("min_lifetime_points")).longValue() <= points.lifetimeEarned()) {
                    expectedTier = (String) t.get("tier_name");
                }
            }
            assertEquals(expectedTier, points.tier(), id + " tier matches SQL thresholds");
        }
        assertTrue(db.query("PRAGMA foreign_key_check").isEmpty());
    }

    // ------------------------------------------------------------------ helpers

    private void use(LavaService s) {
        service = s;
        tools = new LinkedHashMap<>();
        for (SyncToolSpecification spec : LavaMockServer.toolSpecs(s, new JacksonMcpJsonMapper(jackson), jackson)) {
            tools.put(spec.tool().name(), spec);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> call(String tool, Map<String, Object> args) {
        return (Map<String, Object>) rawCall(tool, args).structuredContent();
    }

    private CallToolResult rawCall(String tool, Map<String, Object> args) {
        CallToolResult result = tools.get(tool).callHandler()
                .apply(null, CallToolRequest.builder(tool).arguments(args).build());
        System.out.println("\n>>> " + tool + " " + args + (Boolean.TRUE.equals(result.isError()) ? "  [isError]" : ""));
        System.out.println(((TextContent) result.content().get(0)).text());
        return result;
    }

    private static long num(Map<?, ?> map, String key) {
        return ((Number) map.get(key)).longValue();
    }

    private static Path findRepoMockData() {
        for (String candidate : new String[] {"../mock-data", "mock-data"}) {
            Path p = Paths.get(candidate).toAbsolutePath().normalize();
            if (Files.isRegularFile(p.resolve(DataPaths.SQL_FILE))) {
                return p;
            }
        }
        throw new IllegalStateException("mock-data/ not found from " + Paths.get("").toAbsolutePath());
    }
}

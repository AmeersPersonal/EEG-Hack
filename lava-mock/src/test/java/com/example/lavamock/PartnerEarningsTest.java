/*
 * SIMULATED / MOCK DATA: fictional people, example.com emails, no real credentials.
 * Points earned at dining partners, in the one program the fan picked. Rates are MADE UP.
 *
 *   cd lava-mock && ./mvnw test
 *
 * Works on temp copies of mock-data/. Earning has no MCP tool (only a completed payment may credit
 * points), so it is called on the service; the results are read back through the real tools.
 */
package com.example.lavamock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.example.lavamock.LoyaltyDocs.LedgerEntry;

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import tools.jackson.databind.json.JsonMapper;

class PartnerEarningsTest {

    @TempDir
    Path tmp;

    private final JsonMapper jackson = JsonMapper.builder().build();
    private Map<String, SyncToolSpecification> tools;
    private LavaService service;
    private PartnerEarningsService earnings;

    @BeforeEach
    void setUp() throws Exception {
        Path repoData = findRepoMockData();
        Files.copy(repoData.resolve(DataPaths.SQL_FILE), tmp.resolve(DataPaths.SQL_FILE));
        Files.copy(repoData.resolve(DataPaths.JSON_FILE), tmp.resolve(DataPaths.JSON_FILE));
        service = LavaService.open(DataPaths.inDirectory(tmp), jackson);
        earnings = service.partnerEarnings();
        tools = new LinkedHashMap<>();
        for (SyncToolSpecification spec : LavaMockServer.toolSpecs(service, new JacksonMcpJsonMapper(jackson), jackson)) {
            tools.put(spec.tool().name(), spec);
        }
    }

    @Test
    void teamPointsEarnAtPartnerMultiplierAndShowInLedger() {
        // Knicks: 5 KnicksPoints per $ x 2.5 at Penn Plaza Noodle Bar. $40.00 -> 500.
        Map<String, Object> r = earnings.earn("cs_1", "LVA-2003", "DP-NYC-01", "LAVA", 4000);
        assertEquals("ok", r.get("status"));
        assertEquals("KnicksPoints", r.get("currency"));
        assertEquals(500L, num(r, "points_earned"));
        assertEquals(6817L, num(r, "team_points_balance"));
        assertEquals(false, r.get("duplicate"));

        Map<String, Object> points = call("get_team_points", Map.of("lava_fan_id", "LVA-2003"));
        assertEquals(6817L, num(points, "balance"));
        assertEquals(12917L, num(points, "lifetime_earned"));
        Map<?, ?> newest = (Map<?, ?>) ((List<?>) points.get("recent_ledger")).get(0);
        assertEquals("earn", newest.get("type"));
        assertEquals(500L, ((Number) newest.get("amount")).longValue());

        // Bilt balance untouched: one program per purchase.
        assertEquals(131900L, biltBalance("BLT-1003"));
        assertLedgerMatchesBalance("LVA-2003");

        Map<String, Object> history = call("get_partner_earnings", Map.of("lava_fan_id", "LVA-2003"));
        assertEquals(1, ((List<?>) history.get("earnings")).size());
        assertEquals(500L, num(history, "total_team_points_earned"));
        assertEquals(0L, num(history, "total_bilt_points_earned"));
    }

    @Test
    void biltPointsEarnOnlyWithCheckinConsent() {
        // 1 Bilt Point per $ x 2.5 -> $40.00 earns 100.
        Map<String, Object> r = earnings.earn("cs_2", "LVA-2003", "DP-NYC-01", "BILT", 4000);
        assertEquals("ok", r.get("status"));
        assertEquals(100L, num(r, "points_earned"));
        assertEquals("BLT-1003", r.get("bilt_member_id"));
        assertEquals(132000L, biltBalance("BLT-1003"));
        assertEquals(6317L, num(call("get_team_points", Map.of("lava_fan_id", "LVA-2003")), "balance"));

        // Dallas consented to check-ins (profile_and_checkins): Bilt earning is allowed. 2x on $25.50 -> 51.
        assertEquals(51L, num(earnings.earn("cs_3", "LVA-2002", "DP-DAL-01", "BILT", 2550), "points_earned"));
        assertEquals(12451L, biltBalance("BLT-1002"));

        // Los Angeles is not linked: no Bilt Points, but team points are fine.
        assertEquals("not_linked", earnings.earn("cs_4", "LVA-2004", "DP-LAX-01", "BILT", 2000).get("reason"));
        assertEquals("ok", earnings.earn("cs_4", "LVA-2004", "DP-LAX-01", "LAVA", 1000).get("status"));
    }

    @Test
    void aPurchaseEarnsOnceAndIsReversedOnce() {
        earnings.earn("cs_5", "LVA-2003", "DP-NYC-01", "BILT", 4000);
        Map<String, Object> again = earnings.earn("cs_5", "LVA-2003", "DP-NYC-01", "LAVA", 9000);
        assertEquals(true, again.get("duplicate"));
        assertEquals("ok", again.get("status"));
        assertEquals("BILT", again.get("program"));
        assertEquals(132000L, biltBalance("BLT-1003"));
        assertEquals(6317L, num(call("get_team_points", Map.of("lava_fan_id", "LVA-2003")), "balance"));

        Map<String, Object> reversed = earnings.reverse("cs_5");
        assertEquals(100L, num(reversed, "points_reversed"));
        assertEquals(false, reversed.get("already_reversed"));
        assertEquals(131900L, biltBalance("BLT-1003"));
        assertEquals(true, earnings.reverse("cs_5").get("already_reversed"));
        assertEquals(131900L, biltBalance("BLT-1003"));

        Map<String, Object> history = call("get_partner_earnings", Map.of("lava_fan_id", "LVA-2003"));
        assertEquals("reversed", ((Map<?, ?>) ((List<?>) history.get("earnings")).get(0)).get("status"));
        assertEquals(0L, num(history, "total_bilt_points_earned"));
    }

    @Test
    void teamTierRisesWithEarningAndFallsBackOnReversal() {
        // Lakers fan: lifetime 2,400, Starting Five at 3,000. 15/$ x 2 on $20.00 -> 600.
        Map<String, Object> r = earnings.earn("cs_6", "LVA-2004", "DP-LAX-01", "LAVA", 2000);
        assertEquals(600L, num(r, "points_earned"));
        assertEquals("Starting Five", r.get("tier"));
        assertEquals(true, r.get("tier_changed"));

        earnings.reverse("cs_6");
        Map<String, Object> points = call("get_team_points", Map.of("lava_fan_id", "LVA-2004"));
        assertEquals(2400L, num(points, "balance"));
        assertEquals(2400L, num(points, "lifetime_earned"));
        assertEquals("Sixth Man", points.get("tier"));
        assertEquals("reversal", ((Map<?, ?>) ((List<?>) points.get("recent_ledger")).get(0)).get("type"));
        assertLedgerMatchesBalance("LVA-2004");
    }

    @Test
    void checkIsReadOnlyAndRejectsBadInput() {
        Map<String, Object> check = earnings.check("LVA-2001", "DP-MIA-01", "LAVA");
        assertEquals("ok", check.get("status"));
        assertEquals(30.0, ((Number) check.get("points_per_dollar")).doubleValue()); // 10/$ x 3
        assertEquals("3x", ((Map<?, ?>) check.get("dining_partner")).get("points_multiplier"));
        assertEquals(0, ((List<?>) call("get_partner_earnings", Map.of("lava_fan_id", "LVA-2001"))
                .get("earnings")).size());

        assertEquals("invalid_program", earnings.check("LVA-2001", "DP-MIA-01", "CASH").get("reason"));
        assertEquals("partner_not_found", earnings.check("LVA-2001", "DP-XXX", "LAVA").get("reason"));
        assertEquals("fan_not_found", earnings.check("LVA-9999", "DP-MIA-01", "LAVA").get("reason"));
        assertEquals("invalid_amount", earnings.earn("cs_7", "LVA-2001", "DP-MIA-01", "LAVA", 0).get("reason"));
        assertEquals("invalid_reference", earnings.earn(" ", "LVA-2001", "DP-MIA-01", "LAVA", 100).get("reason"));
        assertEquals("earning_not_found", earnings.reverse("cs_none").get("reason"));
        assertEquals("fan_not_found", call("get_partner_earnings", Map.of("lava_fan_id", "LVA-9999")).get("reason"));
        assertTrue(service.identityStore().query("PRAGMA foreign_key_check").isEmpty());
    }

    // ------------------------------------------------------------------ helpers

    private long biltBalance(String member) {
        return num(service.identityStore().findMember(member).orElseThrow(), "points_balance");
    }

    private void assertLedgerMatchesBalance(String fan) {
        FanDocumentStore fans = new FanDocumentStore(tmp.resolve(DataPaths.JSON_LOCAL_FILE),
                tmp.resolve(DataPaths.JSON_FILE), jackson);
        Map<String, Object> doc = fans.find(fan).orElseThrow();
        long sum = LoyaltyDocs.ledger(jackson, doc).stream().mapToLong(LedgerEntry::amount).sum();
        assertEquals(LoyaltyDocs.points(jackson, doc).balance().longValue(), sum, fan + " balance = sum of ledger");
        assertFalse(LoyaltyDocs.ledger(jackson, doc).stream().anyMatch(e -> e.amount() == 0));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> call(String tool, Map<String, Object> args) {
        return (Map<String, Object>) tools.get(tool).callHandler()
                .apply(null, CallToolRequest.builder(tool).arguments(args).build()).structuredContent();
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

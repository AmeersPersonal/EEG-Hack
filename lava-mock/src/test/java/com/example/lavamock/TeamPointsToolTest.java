/*
 * SIMULATED / MOCK DATA: fictional people, example.com emails, no real credentials.
 * Team points tools for all 4 demo users, plus the exchange rules and all-or-nothing writes.
 * Team currencies and exchange rates are MADE UP.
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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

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

    /** A normal day (not the 1st). */
    private static final Clock DEC_12 = clockAt("2026-12-12T18:00:00Z");
    /** Rent day. */
    private static final Clock JAN_1 = clockAt("2027-01-01T15:00:00Z");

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
        use(LavaService.open(DataPaths.inDirectory(tmp), jackson, DEC_12));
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

    @Test
    void previewExchangeForAllFourUsersChangesNothing() throws Exception {
        String jsonBefore = Files.readString(tmp.resolve(DataPaths.JSON_LOCAL_FILE));
        long txBefore = exchangeRows();

        // fan, team points, bilt points, left over, can exchange, blocker
        Object[][] expected = {
                {"LVA-2001", 2000, 500L, 0L, true, null},                            // 4 per Bilt Point
                {"LVA-2002", 1000, 200L, 0L, false, "consent_scope_excludes_exchange"}, // profile_and_checkins
                {"LVA-2003", 3001, 1000L, 1L, true, null},                           // 3 per Bilt Point, 1 left over
                {"LVA-2004", 1200, 200L, 0L, false, "not_linked"}};                   // 6 per Bilt Point
        for (Object[] e : expected) {
            Map<String, Object> r = call("preview_exchange", Map.of("lava_fan_id", e[0], "team_points", e[1]));
            assertEquals("ok", r.get("status"));
            assertEquals(e[2], num(r, "total_bilt_points"));
            assertEquals(e[3], num(r, "team_points_left_over"));
            assertEquals(false, r.get("rent_day"));
            assertEquals(0L, num(r, "rent_day_bonus_points"));
            assertEquals(e[4], r.get("can_exchange"));
            List<?> blockers = (List<?>) r.get("blockers");
            if (e[5] == null) {
                assertTrue(blockers.isEmpty());
            } else {
                assertEquals(e[5], ((Map<?, ?>) blockers.get(0)).get("reason"));
            }
        }
        assertEquals(jsonBefore, Files.readString(tmp.resolve(DataPaths.JSON_LOCAL_FILE)), "preview wrote JSON");
        assertEquals(txBefore, exchangeRows(), "preview wrote SQL");
    }

    @Test
    void exchangeTeamPointsForAllFourUsers() {
        // Miami: full consent, success.
        Map<String, Object> mia = exchange("BLT-1001", "LVA-2001", 2000);
        assertEquals("ok", mia.get("status"));
        assertEquals(2000L, num(mia, "team_points_spent"));
        assertEquals(500L, num(mia, "bilt_points_received"));
        assertEquals(21750L, num(mia, "team_points_balance"));
        assertEquals(48750L, num(mia, "bilt_points_balance"));
        assertEquals(2L, num(mia, "exchange_id"), "seed already has exchange 1");
        assertBothSidesRecorded("BLT-1001", "LVA-2001", 2L, 2000, 500, 21750);

        // Dallas: linked, but profile_and_checkins doesn't cover offers or checkout.
        Map<String, Object> dal = exchange("BLT-1002", "LVA-2002", 1000);
        assertEquals("error", dal.get("status"));
        assertEquals("consent_scope_excludes_exchange", dal.get("reason"));
        assertEquals(12032L, balance("LVA-2002"));

        // Knicks: full consent, rate 3, the left-over point stays in the balance.
        Map<String, Object> nyk = exchange("BLT-1003", "LVA-2003", 3001);
        assertEquals("ok", nyk.get("status"));
        assertEquals(3000L, num(nyk, "team_points_spent"));
        assertEquals(1000L, num(nyk, "bilt_points_received"));
        assertEquals(132900L, num(nyk, "bilt_points_balance"));
        assertBothSidesRecorded("BLT-1003", "LVA-2003", num(nyk, "exchange_id"), 3000, 1000, 3317);

        // LA: not linked.
        Map<String, Object> la = exchange("BLT-1004", "LVA-2004", 1200);
        assertEquals("not_linked", la.get("reason"));

        // The new exchange shows up first in the fan's recent ledger.
        Map<?, ?> newest = (Map<?, ?>) ((List<?>) call("get_team_points", Map.of("lava_fan_id", "LVA-2001"))
                .get("recent_ledger")).get(0);
        assertEquals("exchange", newest.get("type"));
        assertEquals(-2000L, ((Number) newest.get("amount")).longValue());
    }

    // ------------------------------------------------------------------ exchange rules

    @Test
    void unlinkedLaUserIsRejectedUntilLinked() throws Exception {
        String jsonBefore = Files.readString(tmp.resolve(DataPaths.JSON_LOCAL_FILE));
        long txBefore = exchangeRows();

        CallToolResult raw = rawCall("exchange_team_points",
                Map.of("bilt_member_id", "BLT-1004", "lava_fan_id", "LVA-2004", "team_points", 1200));
        Map<?, ?> r = (Map<?, ?>) raw.structuredContent();
        assertTrue(raw.isError());
        assertEquals("error", r.get("status"));
        assertEquals("not_linked", r.get("reason"));
        assertTrue(((String) r.get("message")).contains("not linked"));
        assertEquals(jsonBefore, Files.readString(tmp.resolve(DataPaths.JSON_LOCAL_FILE)));
        assertEquals(txBefore, exchangeRows());

        // Once Jordan consents with scope full, the same exchange works.
        call("link_accounts", Map.of("bilt_member_id", "BLT-1004", "lava_fan_id", "LVA-2004", "consent_scope", "full"));
        Map<String, Object> ok = exchange("BLT-1004", "LVA-2004", 1200);
        assertEquals("ok", ok.get("status"));
        assertEquals(200L, num(ok, "bilt_points_received"));
        assertEquals(2350L, num(ok, "bilt_points_balance"));
    }

    @Test
    void amountBelowMinimumIsRejected() {
        assertEquals("below_minimum", exchange("BLT-1001", "LVA-2001", 500).get("reason"));   // Heat min 1000
        assertEquals("below_minimum", exchange("BLT-1003", "LVA-2003", 1499).get("reason"));  // Knicks min 1500
        assertEquals(23750L, balance("LVA-2001"));
    }

    @Test
    void overTheDailyCapIsRejected() {
        // Heat cap: 10,000 HeatPoints per fan per UTC day.
        assertEquals("ok", exchange("BLT-1001", "LVA-2001", 6000).get("status"));
        Map<String, Object> over = exchange("BLT-1001", "LVA-2001", 6000);
        assertEquals("daily_cap_exceeded", over.get("reason"));
        assertEquals(4000L, num(over, "remaining_today"));
        assertEquals(17750L, balance("LVA-2001"), "rejected exchange took nothing");
        assertEquals("ok", exchange("BLT-1001", "LVA-2001", 4000).get("status"));

        // The cap resets the next UTC day.
        use(LavaService.open(DataPaths.inDirectory(tmp), jackson, clockAt("2026-12-13T00:00:01Z")));
        assertEquals("ok", exchange("BLT-1001", "LVA-2001", 6000).get("status"));
    }

    @Test
    void moreThanTheBalanceIsRejected() {
        // Knicks balance is 6,317, under the 12,000 cap, so the balance check is what fails.
        Map<String, Object> r = exchange("BLT-1003", "LVA-2003", 9000);
        assertEquals("insufficient_balance", r.get("reason"));
        assertEquals(6317L, num(r, "balance"));
    }

    @Test
    void rentDayBonusAppliesOnlyOnTheFirst() {
        for (String notRentDay : List.of("2026-12-12T18:00:00Z", "2026-12-31T23:59:59Z", "2027-01-02T00:00:00Z")) {
            use(LavaService.open(DataPaths.inDirectory(tmp), jackson, clockAt(notRentDay)));
            Map<String, Object> p = call("preview_exchange", Map.of("lava_fan_id", "LVA-2001", "team_points", 2000));
            assertEquals(false, p.get("rent_day"), notRentDay);
            assertEquals(500L, num(p, "total_bilt_points"), notRentDay);
        }
        for (String rentDay : List.of("2027-01-01T00:00:00Z", "2027-02-01T23:59:59Z")) {
            use(LavaService.open(DataPaths.inDirectory(tmp), jackson, clockAt(rentDay)));
            Map<String, Object> p = call("preview_exchange", Map.of("lava_fan_id", "LVA-2001", "team_points", 2000));
            assertEquals(true, p.get("rent_day"), rentDay);
            assertEquals(50L, num(p, "rent_day_bonus_points"), rentDay); // Heat: +10%
            assertEquals(550L, num(p, "total_bilt_points"), rentDay);
        }

        // Each team has its own bonus: Lakers +20% (200 -> 240), Knicks +5% (1000 -> 1050).
        use(LavaService.open(DataPaths.inDirectory(tmp), jackson, JAN_1));
        assertEquals(240L, num(call("preview_exchange", Map.of("lava_fan_id", "LVA-2004", "team_points", 1200)),
                "total_bilt_points"));

        // The real exchange on the 1st pays the bonus too.
        Map<String, Object> nyk = exchange("BLT-1003", "LVA-2003", 3000);
        assertEquals(1050L, num(nyk, "bilt_points_received"));
        assertEquals(50L, num((Map<?, ?>) nyk.get("breakdown"), "rent_day_bonus_points"));
    }

    @Test
    void badAmountsAndMismatchedLinksAreRejected() {
        assertEquals("invalid_amount", exchange("BLT-1001", "LVA-2001", "12.5").get("reason"));
        assertEquals("invalid_amount", exchange("BLT-1001", "LVA-2001", "lots").get("reason"));
        assertEquals("invalid_amount", exchange("BLT-1001", "LVA-2001", 0).get("reason"));
        assertEquals("invalid_amount", call("preview_exchange",
                Map.of("lava_fan_id", "LVA-2001", "team_points", -5)).get("reason"));
        assertEquals("link_mismatch", exchange("BLT-1001", "LVA-2003", 3000).get("reason"));
        assertEquals("member_not_found", exchange("BLT-9999", "LVA-2001", 2000).get("reason"));
        assertEquals("missing_argument", call("exchange_team_points",
                Map.of("bilt_member_id", "BLT-1001", "lava_fan_id", "LVA-2001")).get("reason"));
    }

    // ------------------------------------------------------------------ all or nothing

    @Test
    void jsonWriteFailureRollsBackSql() {
        IdentityStore db = new IdentityStore(tmp.resolve(DataPaths.DB_FILE), tmp.resolve(DataPaths.SQL_FILE));
        FailingFanStore fans = new FailingFanStore(tmp);
        use(new LavaService(db, fans, jackson, DEC_12));
        Map<String, Object> docBefore = fans.find("LVA-2001").orElseThrow();
        long txBefore = exchangeRows();

        fans.failWrites = true;
        Map<String, Object> r = exchange("BLT-1001", "LVA-2001", 2000);
        fans.failWrites = false;

        assertEquals("exchange_failed", r.get("reason"));
        assertEquals(true, r.get("rolled_back"));
        assertEquals(txBefore, exchangeRows(), "SQL insert rolled back");
        assertEquals(48250L, biltBalance("BLT-1001"), "Bilt Points credit rolled back");
        assertEquals(docBefore, fans.find("LVA-2001").orElseThrow(), "JSON untouched");
    }

    @Test
    void sqlCommitFailureRestoresJson() {
        IdentityStore db = new IdentityStore(tmp.resolve(DataPaths.DB_FILE), tmp.resolve(DataPaths.SQL_FILE)) {
            @Override
            protected void commit(Connection c) throws SQLException {
                throw new SQLException("simulated commit failure");
            }
        };
        FanDocumentStore fans = new FanDocumentStore(tmp.resolve(DataPaths.JSON_LOCAL_FILE),
                tmp.resolve(DataPaths.JSON_FILE), jackson);
        use(new LavaService(db, fans, jackson, DEC_12));
        Map<String, Object> docBefore = fans.find("LVA-2001").orElseThrow();
        long txBefore = exchangeRows();

        Map<String, Object> r = exchange("BLT-1001", "LVA-2001", 2000);

        assertEquals("exchange_failed", r.get("reason"));
        assertEquals(true, r.get("rolled_back"));
        assertEquals(txBefore, exchangeRows(), "SQL rolled back");
        assertEquals(48250L, biltBalance("BLT-1001"));
        assertEquals(docBefore, fans.find("LVA-2001").orElseThrow(), "JSON ledger entry and balance undone");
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
                    assertTrue(e.amount() < 0, id + " redeem/exchange < 0");
                }
                if (LedgerEntry.EXCHANGE.equals(e.type())) {
                    Map<String, Object> row = db.query("SELECT * FROM exchange_transactions WHERE id = ?",
                            e.exchangeId()).get(0);
                    assertEquals(id, row.get("lava_fan_id"));
                    assertEquals(-e.amount(), ((Number) row.get("team_points_spent")).longValue());
                    assertEquals(e.biltPointsReceived(), ((Number) row.get("bilt_points_received")).longValue());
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

    /** Fan store whose writes can be made to fail, to simulate a JSON write error. */
    static final class FailingFanStore extends FanDocumentStore {
        volatile boolean failWrites;

        FailingFanStore(Path dir) {
            super(dir.resolve(DataPaths.JSON_LOCAL_FILE), dir.resolve(DataPaths.JSON_FILE), JsonMapper.builder().build());
        }

        @Override
        public synchronized Optional<Map<String, Object>> update(String lavaFanId, Consumer<Map<String, Object>> change) {
            if (failWrites) {
                throw new UncheckedIOException(new IOException("simulated JSON write failure"));
            }
            return super.update(lavaFanId, change);
        }
    }

    private void use(LavaService s) {
        service = s;
        tools = new LinkedHashMap<>();
        for (SyncToolSpecification spec : LavaMockServer.toolSpecs(s, new JacksonMcpJsonMapper(jackson), jackson)) {
            tools.put(spec.tool().name(), spec);
        }
    }

    private Map<String, Object> exchange(String member, String fan, Object teamPoints) {
        return call("exchange_team_points", Map.of("bilt_member_id", member, "lava_fan_id", fan, "team_points", teamPoints));
    }

    private void assertBothSidesRecorded(String member, String fan, long id, long spent, long received, long newBalance) {
        Map<String, Object> row = service.identityStore().query("SELECT * FROM exchange_transactions WHERE id = ?", id).get(0);
        assertEquals(member, row.get("bilt_member_id"));
        assertEquals(fan, row.get("lava_fan_id"));
        assertEquals(spent, ((Number) row.get("team_points_spent")).longValue());
        assertEquals(received, ((Number) row.get("bilt_points_received")).longValue());
        assertEquals("2026-12-12T18:00:00Z", row.get("created_at"));

        assertEquals(newBalance, balance(fan));
        FanDocumentStore fans = new FanDocumentStore(tmp.resolve(DataPaths.JSON_LOCAL_FILE), null, jackson);
        List<LedgerEntry> ledger = LoyaltyDocs.ledger(jackson, fans.find(fan).orElseThrow());
        LedgerEntry last = ledger.get(ledger.size() - 1);
        assertEquals(LedgerEntry.EXCHANGE, last.type());
        assertEquals(-spent, last.amount());
        assertEquals(id, last.exchangeId());
        assertEquals(received, last.biltPointsReceived());
    }

    private long balance(String fan) {
        return num(call("get_team_points", Map.of("lava_fan_id", fan)), "balance");
    }

    private long biltBalance(String member) {
        return ((Number) service.identityStore().findMember(member).orElseThrow().get("points_balance")).longValue();
    }

    private long exchangeRows() {
        return ((Number) service.identityStore().query("SELECT count(*) AS n FROM exchange_transactions")
                .get(0).get("n")).longValue();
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

    private static Clock clockAt(String instant) {
        return Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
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

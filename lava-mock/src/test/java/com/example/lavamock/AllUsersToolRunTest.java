/*
 * SIMULATED / MOCK DATA: fictional people, example.com emails, no real credentials.
 * Quick run of every mock LAVA tool for all 4 demo users. Prints each result.
 *
 *   cd lava-mock && ./mvnw test
 *
 * Works on temp copies of mock-data/, so the repo's data files are never modified.
 */
package com.example.lavamock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import tools.jackson.databind.json.JsonMapper;

class AllUsersToolRunTest {

    /** bilt_member_id, lava_fan_id, team, home venue. */
    private static final List<String[]> USERS = List.of(
            new String[] {"BLT-1001", "LVA-2001", "Miami Heat", "Kaseya Center"},
            new String[] {"BLT-1002", "LVA-2002", "Dallas Mavericks", "American Airlines Center"},
            new String[] {"BLT-1003", "LVA-2003", "New York Knicks", "Madison Square Garden"},
            new String[] {"BLT-1004", "LVA-2004", "Los Angeles Lakers", "Crypto.com Arena"});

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

        var paths = DataPaths.inDirectory(tmp);
        service = new LavaService(new IdentityStore(paths.database(),paths.sqlScript()),
                new FanDocumentStore(paths.fanDocuments(),paths.fanSeed(),jackson), jackson,
                new com.example.lavamock.sports.SportsCatalog(tmp.resolve("sports.db")));
        tools = new LinkedHashMap<>();
        for (SyncToolSpecification spec : LavaMockServer.toolSpecs(service, new JacksonMcpJsonMapper(jackson), jackson)) {
            tools.put(spec.tool().name(), spec);
        }
    }

    @Test
    void findGamesListsDemoGamesByLeagueAndState() {
        assertEquals(0, com.example.lavamock.sports.importer.SportsImport.run(
                new String[] {"demo", "--db", tmp.resolve("sports.db").toString()}));
        var nfl = call("find_games", Map.of("league", "nfl", "where", "any"));
        assertEquals(8, ((List<?>) nfl.get("games")).size());
        var texas = call("find_games", Map.of("league", "any", "where", "TX"));
        @SuppressWarnings("unchecked") var games = (List<Map<String, Object>>) texas.get("games");
        assertEquals(5, games.size()); // one per league
        for (var g : games) {
            assertEquals("TX", g.get("state"));
            assertEquals(true, g.get("simulated"));
            assertEquals("simulated", ((Map<?, ?>) g.get("ticketPrice")).get("price_source"));
        }
        var colts = call("find_games", Map.of("league", "any", "where", "colts"));
        assertEquals(1, ((List<?>) colts.get("games")).size());
    }

    @Test
    void importedGamesAreSeparateFromFictionalPasses() throws Exception {
        Map<String,Object> args = Map.of("lava_fan_id", "LVA-2003");
        var before = call("get_fan_profile", args);
        assertFalse(before.containsKey("public_schedule"));
        try (var db = java.sql.DriverManager.getConnection("jdbc:sqlite:" + tmp.resolve("sports.db"));
             var stmt = db.createStatement()) {
            stmt.execute("CREATE TABLE games(id,league,day,venue_id,body,observed)");
            stmt.execute("CREATE TABLE venues(id,body)");
            stmt.execute("CREATE TABLE tickets(game_id,body,observed)");
            stmt.execute("""
                    INSERT INTO games VALUES ('nba-17','NBA',date('now'),null,
                    '{"id":"nba-17","home":"New York Knicks","away":"Miami Heat","status":"scheduled"}',unixepoch())
                    """);
        }
        var after = call("get_fan_profile", args);
        assertEquals(before.get("document"),after.get("document"));
        assertEquals(1, ((List<?>)after.get("public_schedule")).size());
        var other = call("get_fan_profile", Map.of("lava_fan_id","LVA-2002"));
        assertEquals(List.of(),other.get("public_schedule"));
    }

    @Test
    void runsEveryToolForAllFourUsers() {
        assertEquals(List.of("get_fan_profile", "get_team_offers", "get_linked_fan", "link_accounts", "record_checkin",
                "get_team_points", "get_rewards_catalog", "get_partner_earnings", "get_game_day_context", "find_games"),
                List.copyOf(tools.keySet()));
        tools.values().forEach(t -> assertTrue(t.tool().description().startsWith("SIMULATED"), t.tool().name()));

        for (String[] u : USERS) {
            String member = u[0], fan = u[1], team = u[2], venue = u[3];
            banner(member + " / " + fan + " (" + team + ")");

            Map<String, Object> linked = call("get_linked_fan", Map.of("bilt_member_id", member));
            if (member.equals("BLT-1004")) {
                assertEquals("not_linked", linked.get("status"));
                Map<String, Object> link = call("link_accounts",
                        Map.of("bilt_member_id", member, "lava_fan_id", fan, "consent_scope", "full"));
                assertEquals("linked", link.get("status"));
                assertEquals("linked", call("get_linked_fan", Map.of("bilt_member_id", member)).get("status"));
            } else {
                assertEquals("linked", linked.get("status"));
                assertEquals(fan, linked.get("lava_fan_id"));
            }

            Map<String, Object> profile = call("get_fan_profile", Map.of("lava_fan_id", fan));
            assertEquals("ok", profile.get("status"));
            int before = checkinCount(profile);

            Map<String, Object> offers = call("get_team_offers", Map.of("team", team));
            assertFalse(((List<?>) offers.get("offers")).isEmpty(), "offers for " + team);

            Map<String, Object> checkin = call("record_checkin", Map.of("lava_fan_id", fan, "venue", venue));
            assertEquals("ok", checkin.get("status"));
            assertEquals(before + 1, ((Number) checkin.get("total_checkins")).intValue());
            assertFalse(((List<?>) checkin.get("qualifying_offers")).isEmpty());
            assertEquals("checkin_venue", ((Map<?, ?>) checkin.get("dining_partner")).get("matched_by"));
        }

        // Tier filtering: a Single Game fan sees only Single Game offers; Season Ticket sees all three.
        assertEquals(1, qualifyingCount("LVA-2004", "Crypto.com Arena"));
        assertEquals(3, qualifyingCount("LVA-2001", "Kaseya Center"));
        assertEquals(2, qualifyingCount("LVA-2002", "American Airlines Center"));
    }

    @Test
    void consentScopeGatesBiltRewards() {
        banner("Consent gating");
        // Dallas consented to profile_and_checkins: eligible.
        Map<?, ?> dal = (Map<?, ?>) call("record_checkin",
                Map.of("lava_fan_id", "LVA-2002", "venue", "American Airlines Center")).get("bilt_rewards");
        assertEquals(true, dal.get("eligible"));
        assertEquals(List.of("BILT", "LAVA"), pointsOptions("LVA-2002", "American Airlines Center"));

        // LA before linking: not eligible.
        Map<?, ?> laBefore = (Map<?, ?>) call("record_checkin",
                Map.of("lava_fan_id", "LVA-2004", "venue", "Crypto.com Arena")).get("bilt_rewards");
        assertEquals("not_linked", laBefore.get("reason"));
        assertEquals(List.of("LAVA"), pointsOptions("LVA-2004", "Crypto.com Arena"));

        // LA links with profile_only: still not eligible for check-in based rewards.
        call("link_accounts", Map.of("bilt_member_id", "BLT-1004", "lava_fan_id", "LVA-2004",
                "consent_scope", "profile_only"));
        Map<?, ?> laAfter = (Map<?, ?>) call("record_checkin",
                Map.of("lava_fan_id", "LVA-2004", "venue", "Some Other Arena")).get("bilt_rewards");
        assertEquals("consent_scope_excludes_checkins", laAfter.get("reason"));
    }

    @Test
    void errorCases() {
        banner("Error cases");
        assertEquals("already_linked", call("link_accounts",
                Map.of("bilt_member_id", "BLT-1001", "lava_fan_id", "LVA-2004", "consent_scope", "full")).get("reason"));
        assertEquals("already_linked", call("link_accounts",
                Map.of("bilt_member_id", "BLT-1004", "lava_fan_id", "LVA-2001", "consent_scope", "full")).get("reason"));
        assertEquals("invalid_scope", call("link_accounts",
                Map.of("bilt_member_id", "BLT-1004", "lava_fan_id", "LVA-2004", "consent_scope", "everything")).get("reason"));
        assertEquals("fan_not_found", call("get_fan_profile", Map.of("lava_fan_id", "LVA-9999")).get("reason"));
        assertEquals("member_not_found", call("get_linked_fan", Map.of("bilt_member_id", "BLT-9999")).get("reason"));
        assertEquals("missing_argument", call("record_checkin", Map.of("lava_fan_id", "LVA-2001")).get("reason"));
        assertEquals("fan_not_found", call("record_checkin",
                Map.of("lava_fan_id", "_comment", "venue", "Kaseya Center")).get("reason"));
        assertTrue(((List<?>) call("get_team_offers", Map.of("team", "Nowhere Nets")).get("offers")).isEmpty());
    }

    @Test
    void sqlScriptIsRerunnableAndConstraintsHold() throws Exception {
        IdentityStore db = service.identityStore();
        db.runScript(tmp.resolve(DataPaths.SQL_FILE)); // second run on the same DB
        assertEquals(4L, ((Number) db.query("SELECT count(*) AS n FROM bilt_members").get(0).get("n")).longValue());
        assertEquals(3L, ((Number) db.query("SELECT count(*) AS n FROM identity_links").get(0).get("n")).longValue());
        assertTrue(db.query("PRAGMA foreign_key_check").isEmpty());

        try (Connection c = db.connect(); Statement st = c.createStatement()) {
            assertThrows(SQLException.class, () -> st.execute("INSERT INTO bilt_members VALUES "
                    + "('BLT-X1','Neg Points','neg@example.com','Miami','FL','33132','Gold',-5)"));
            assertThrows(SQLException.class, () -> st.execute("INSERT INTO bilt_members VALUES "
                    + "('BLT-X2','Bad State','state@example.com','Miami','FLA','33132','Gold',5)"));
            assertThrows(SQLException.class, () -> st.execute("INSERT INTO bilt_members VALUES "
                    + "('BLT-X3','Dup Email','maya.rivera@example.com','Miami','FL','33132','Gold',5)"));
            assertThrows(SQLException.class, () -> st.execute("INSERT INTO bilt_members VALUES "
                    + "('BLT-X4','Bad Status','status@example.com','Miami','FL','33132','Diamond',5)"));
            assertThrows(SQLException.class, () -> st.execute("INSERT INTO identity_links VALUES "
                    + "('BLT-404','LVA-404','full','2026-12-11T00:00:00Z')")); // foreign keys enforced
        }
    }

    @Test
    void seedFilesAreNeverWritten() throws Exception {
        Path repoJson = findRepoMockData().resolve(DataPaths.JSON_FILE);
        String repoBefore = Files.readString(repoJson);
        String seedBefore = Files.readString(tmp.resolve(DataPaths.JSON_FILE));
        assertTrue(Files.isRegularFile(tmp.resolve(DataPaths.JSON_LOCAL_FILE)), "working copy created from seed");

        call("record_checkin", Map.of("lava_fan_id", "LVA-2001", "venue", "Kaseya Center"));

        assertEquals(repoBefore, Files.readString(repoJson));
        assertEquals(seedBefore, Files.readString(tmp.resolve(DataPaths.JSON_FILE)));
        assertNotEquals(seedBefore, Files.readString(tmp.resolve(DataPaths.JSON_LOCAL_FILE)));
    }

    @Test
    void deletingWorkingFilesResetsToSeed() {
        call("record_checkin", Map.of("lava_fan_id", "LVA-2004", "venue", "Crypto.com Arena"));
        call("link_accounts", Map.of("bilt_member_id", "BLT-1004", "lava_fan_id", "LVA-2004", "consent_scope", "full"));

        LavaService fresh = LavaService.open(DataPaths.inDirectory(tmp), jackson);
        assertEquals(1, checkinCount(fresh.getFanProfile("LVA-2004")), "still has the check-in before reset");

        assertTrue(tmp.resolve(DataPaths.JSON_LOCAL_FILE).toFile().delete());
        assertTrue(tmp.resolve(DataPaths.DB_FILE).toFile().delete());
        LavaService reset = LavaService.open(DataPaths.inDirectory(tmp), jackson);
        assertEquals(0, checkinCount(reset.getFanProfile("LVA-2004")));
        assertEquals("not_linked", reset.getLinkedFan("BLT-1004").get("status"));
    }

    // ------------------------------------------------------------------ helpers

    @SuppressWarnings("unchecked")
    private Map<String, Object> call(String tool, Map<String, Object> args) {
        CallToolResult result = tools.get(tool).callHandler()
                .apply(null, CallToolRequest.builder(tool).arguments(args).build());
        String text = ((TextContent) result.content().get(0)).text();
        System.out.println("\n>>> " + tool + " " + args + (Boolean.TRUE.equals(result.isError()) ? "  [isError]" : ""));
        System.out.println(text);
        return (Map<String, Object>) result.structuredContent();
    }

    private Object pointsOptions(String fan, String venue) {
        Map<?, ?> checkin = call("record_checkin", Map.of("lava_fan_id", fan, "venue", venue));
        return ((Map<?, ?>) checkin.get("points_choice")).get("options");
    }

    private int qualifyingCount(String fan, String venue) {
        return ((List<?>) call("record_checkin", Map.of("lava_fan_id", fan, "venue", venue)).get("qualifying_offers")).size();
    }

    private static int checkinCount(Map<String, Object> profile) {
        Object checkins = ((Map<?, ?>) profile.get("document")).get("checkins");
        return checkins == null ? 0 : ((List<?>) checkins).size();
    }

    private static void banner(String title) {
        System.out.println("\n==================== " + title + " ====================");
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

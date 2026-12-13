package backend.gameday;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.example.lavamock.DataPaths;

import backend.demo.DemoData;
import backend.gaps.GapLog;
import backend.mcp.BiltConnector.McpTool;
import backend.mcp.MCPCommunication;

/**
 * ============================================================================
 * @file: GameDayPlannerTest
 * @module: gameday
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Planner over temp copies of the SIMULATED seeds, a fixed clock (2026-12-12T15:00Z) and a fake
 *   MCPCommunication that answers omnisearch and get_reservation_availability locally and records
 *   every call. No network, no real Bilt account.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that the game-day plan works signed out, finds real-looking restaurants and tables when
 *   signed in, survives Bilt problems, and never books.
 * ============================================================================
 */
class GameDayPlannerTest {

    private static final Instant NOW = Instant.parse("2026-12-12T15:00:00Z");
    private static final McpTool SEARCH = new McpTool("omnisearch", "search", Map.of("type", "object",
            "properties", Map.of("query", Map.of("type", "string"), "location_name", Map.of("type", "string"),
                    "page_size", Map.of("type", "string")),
            "required", List.of("query")));
    private static final McpTool AVAILABILITY = new McpTool("get_reservation_availability", "tables",
            Map.of("type", "object", "properties", Map.of("start_time", Map.of("type", "string"),
                    "end_time", Map.of("type", "string"), "party_size", Map.of("type", "integer"),
                    "merchant_catalog_id", Map.of("type", "string")),
                    "required", List.of("start_time", "end_time", "party_size", "merchant_catalog_id")));

    @TempDir
    Path tmp;

    private DemoData demo;
    private GapLog gaps;

    /**
     * ============================================================================
     * @function: setUp
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Copies the seeds into the temp directory.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A throwaway copy of the demo for each test.
     * ============================================================================
     */
    @BeforeEach
    void setUp() throws Exception {
        for (String file : new String[] {DataPaths.SQL_FILE, DataPaths.JSON_FILE}) {
            Files.copy(Path.of("..", "mock-data", file), tmp.resolve(file));
        }
        demo = new DemoData(true, tmp.toString());
        gaps = new GapLog();
    }

    /**
     * ============================================================================
     * @function: signedOutPlanHasLavaContextAndNoBiltCalls
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Signed out: lava context, earn options and a window 3h-1h before the Dec 25 noon ET game;
     *   restaurants.status signed_out; zero Bilt calls; booking not performed.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The plan works without a Bilt sign-in.
     * ============================================================================
     */
    @Test
    void signedOutPlanHasLavaContextAndNoBiltCalls() {
        FakeMcp mcp = new FakeMcp(false, List.of(SEARCH, AVAILABILITY), name -> null);
        Map<String, Object> plan = planner(mcp).plan("LVA-2003", "Madison Square Garden", 2);

        Map<?, ?> lava = (Map<?, ?>) plan.get("lava");
        assertEquals(true, lava.get("simulated"));
        assertEquals(2, ((List<?>) lava.get("earn_options")).size());
        Map<?, ?> window = (Map<?, ?>) plan.get("dinner_window");
        assertEquals("2026-12-25T09:00:00-05:00", window.get("start"));
        assertEquals("2026-12-25T11:00:00-05:00", window.get("end"));
        assertEquals("next_home_game", window.get("based_on"));
        assertEquals("signed_out", ((Map<?, ?>) plan.get("restaurants")).get("status"));
        assertEquals(false, ((Map<?, ?>) plan.get("booking")).get("performed"));
        assertTrue(mcp.calls.isEmpty());
    }

    /**
     * ============================================================================
     * @function: signedInPlanFindsRestaurantsAndTables
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One search (args fitted: page_size as a string) then availability for the first 3 distinct
     *   merchant ids found at any depth (duplicates skipped). A failed availability read stays in
     *   its entry. Only the two read-only tools are ever called.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Real restaurants near the arena with their open tables.
     * ============================================================================
     */
    @Test
    void signedInPlanFindsRestaurantsAndTables() {
        Map<String, Object> searchReply = Map.of("sections", List.of(Map.of("results", List.of(
                Map.of("name", "Noodle One", "merchant_catalog_id", "m1"),
                Map.of("title", "Dumpling Two", "merchantCatalogId", "m2"),
                Map.of("name", "Noodle One again", "merchant_catalog_id", "m1"),
                Map.of("name", "Three", "merchant_catalog_id", "m3"),
                Map.of("name", "Four", "merchant_catalog_id", "m4")))));
        FakeMcp mcp = new FakeMcp(true, List.of(SEARCH, AVAILABILITY), name -> name.equals("omnisearch")
                ? ok(name, searchReply) : null);
        mcp.availability = args -> args.get("merchant_catalog_id").equals("m2")
                ? new MCPCommunication.Result(MCPCommunication.Source.BILT, "get_reservation_availability", false,
                        false, null, "Bilt said no", NOW)
                : ok("get_reservation_availability", Map.of("slots", List.of("09:30", "10:15")));

        Map<String, Object> plan = planner(mcp).plan("LVA-2003", "Madison Square Garden", 4);
        Map<?, ?> real = (Map<?, ?>) plan.get("restaurants");
        assertEquals("ok", real.get("status"));
        assertEquals(false, real.get("simulated"));
        List<?> restaurants = (List<?>) real.get("restaurants");
        assertEquals(3, restaurants.size());
        assertEquals("Noodle One", ((Map<?, ?>) restaurants.get(0)).get("name"));
        assertEquals("Dumpling Two", ((Map<?, ?>) restaurants.get(1)).get("name"));
        assertEquals(false, ((Map<?, ?>) restaurants.get(1)).get("ok"));
        assertEquals("Bilt said no", ((Map<?, ?>) restaurants.get(1)).get("error"));
        assertEquals("m3", ((Map<?, ?>) restaurants.get(2)).get("merchant_catalog_id"));

        assertEquals(List.of("omnisearch", "get_reservation_availability", "get_reservation_availability",
                "get_reservation_availability"), mcp.calls.stream().map(c -> c.name).toList());
        Map<String, Object> searchArgs = mcp.calls.get(0).args;
        assertEquals("Noodles and dumplings restaurant", searchArgs.get("query"));
        assertEquals("Madison Square Garden, New York, NY", searchArgs.get("location_name"));
        assertEquals("5", searchArgs.get("page_size"));
        Map<String, Object> tableArgs = mcp.calls.get(1).args;
        assertEquals(4, tableArgs.get("party_size"));
        assertEquals("2026-12-25T09:00:00-05:00", tableArgs.get("start_time"));
    }

    /**
     * ============================================================================
     * @function: biltProblemsShowInThePlanNotAsErrors
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Missing availability tool: tools_missing plus gap; search failure: error; no merchant ids:
     *   no_matches plus gap; Bilt unreachable: unavailable.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A Bilt hiccup never breaks the plan.
     * ============================================================================
     */
    @Test
    void biltProblemsShowInThePlanNotAsErrors() {
        assertEquals("tools_missing", restaurantsStatus(new FakeMcp(true, List.of(SEARCH), name -> null)));
        assertTrue(gaps.all().stream().anyMatch(g -> g.id().equals("gameday.tools-missing")));

        assertEquals("error", restaurantsStatus(new FakeMcp(true, List.of(SEARCH, AVAILABILITY),
                name -> new MCPCommunication.Result(MCPCommunication.Source.BILT, name, false, false, null,
                        "rate limited", NOW))));

        assertEquals("no_matches", restaurantsStatus(new FakeMcp(true, List.of(SEARCH, AVAILABILITY),
                name -> ok(name, Map.of("results", List.of(Map.of("name", "No id")))))));
        assertTrue(gaps.all().stream().anyMatch(g -> g.id().equals("gameday.no-merchant-id")));

        FakeMcp down = new FakeMcp(true, List.of(SEARCH, AVAILABILITY), name -> null);
        down.unreachable = true;
        assertEquals("unavailable", restaurantsStatus(down));
    }

    /**
     * ============================================================================
     * @function: windowFallsBackToSoonWithoutAGame
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   An away venue has no home game: the window starts at the next quarter hour 30+ min from now
     *   (10:30 ET) for 2 h, in the zone of the fan's home partner.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   With no game, it plans dinner soon.
     * ============================================================================
     */
    @Test
    void windowFallsBackToSoonWithoutAGame() {
        Map<String, Object> plan = planner(new FakeMcp(false, List.of(), name -> null))
                .plan("LVA-2003", "TD Garden", 2);
        Map<?, ?> window = (Map<?, ?>) plan.get("dinner_window");
        assertEquals("2026-12-12T10:30:00-05:00", window.get("start"));
        assertEquals("2026-12-12T12:30:00-05:00", window.get("end"));
        assertEquals("now", window.get("based_on"));
        assertNull(((Map<?, ?>) plan.get("lava")).get("next_home_game"));
    }

    /**
     * ============================================================================
     * @function: badInputIsRefused
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   400 party size 0 or 21 and blank venue, 404 unknown fan; no Bilt call is made.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Clear errors for bad requests.
     * ============================================================================
     */
    @Test
    void badInputIsRefused() {
        FakeMcp mcp = new FakeMcp(true, List.of(SEARCH, AVAILABILITY), name -> null);
        GameDayPlanner planner = planner(mcp);
        assertEquals(HttpStatus.BAD_REQUEST, statusOf(() -> planner.plan("LVA-2003", "Madison Square Garden", 0)));
        assertEquals(HttpStatus.BAD_REQUEST, statusOf(() -> planner.plan("LVA-2003", "Madison Square Garden", 21)));
        assertEquals(HttpStatus.BAD_REQUEST, statusOf(() -> planner.plan("LVA-2003", " ", 2)));
        assertEquals(HttpStatus.NOT_FOUND, statusOf(() -> planner.plan("LVA-9999", "Madison Square Garden", 2)));
        assertTrue(mcp.calls.isEmpty());
    }

    /**
     * ============================================================================
     * @function: fitDropsUnknownKeysAndChecksRequired
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   fit drops keys the schema does not list, stringifies numbers for string properties, and
     *   returns null for a missing tool or required key.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Asks Bilt only in shapes it accepts.
     * ============================================================================
     */
    @Test
    void fitDropsUnknownKeysAndChecksRequired() {
        assertEquals(Map.of("query", "tacos", "page_size", "5"),
                GameDayPlanner.fit(SEARCH, Map.of("query", "tacos", "page_size", 5, "unknown", 1)));
        assertNull(GameDayPlanner.fit(SEARCH, Map.of("page_size", 5)));
        assertNull(GameDayPlanner.fit(null, Map.of("query", "tacos")));
        assertFalse(GameDayPlanner.merchants(Map.of("a", List.of(1, "x"))).iterator().hasNext());
    }

    /**
     * ============================================================================
     * @function: anyCatalogVenueGetsItsGameAndNearbyRestaurants
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Knicks fan at Fenway Park: no fan game and no local LAVA partner there (only a
     *   fan_home_venue match), so the plan adds the catalog game, times dinner from it, and searches
     *   Bilt for "restaurant" near Fenway in Boston, not the fan's New York partner.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Game day works at every venue, with restaurants in the right city.
     * ============================================================================
     */
    @Test
    void anyCatalogVenueGetsItsGameAndNearbyRestaurants() {
        Map<String, Object> fenway = Map.of("id", "demo-mlb-02", "league", "MLB", "status", "scheduled",
                "startUtc", "2026-12-14T00:10:00Z", "date", "2026-12-13", "home", "Boston Red Sox",
                "away", "Baltimore Orioles", "venueName", "Fenway Park", "city", "Boston", "state", "MA");
        backend.sports.SportsStore sports = new backend.sports.SportsStore(tmp.resolve("sports.db").toString()) {
            @Override
            public List<Map<String, Object>> games(java.time.LocalDate from, java.time.LocalDate to, String league,
                                                   String team) {
                return List.of(fenway);
            }
        };
        FakeMcp mcp = new FakeMcp(true, List.of(SEARCH, AVAILABILITY), name -> null);
        Map<String, Object> plan = new GameDayPlanner(demo, mcp, gaps, Clock.fixed(NOW, ZoneOffset.UTC), sports)
                .plan("LVA-2003", "fenway park", 2);
        assertEquals("demo-mlb-02", ((Map<?, ?>) plan.get("game")).get("id"));
        assertEquals("next_home_game", ((Map<?, ?>) plan.get("dinner_window")).get("based_on"));
        Map<String, Object> search = mcp.calls.getFirst().args();
        assertEquals("restaurant", search.get("query"));
        assertEquals("Fenway Park, Boston, MA", search.get("location_name"));
    }

    // ------------------------------------------------------------------ helpers

    private GameDayPlanner planner(FakeMcp mcp) {
        return new GameDayPlanner(demo, mcp, gaps, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private String restaurantsStatus(FakeMcp mcp) {
        return (String) ((Map<?, ?>) planner(mcp).plan("LVA-2003", "Madison Square Garden", 2).get("restaurants"))
                .get("status");
    }

    private static MCPCommunication.Result ok(String tool, Object data) {
        return new MCPCommunication.Result(MCPCommunication.Source.BILT, tool, false, true, data, null, NOW);
    }

    private static HttpStatus statusOf(Runnable call) {
        return HttpStatus.valueOf(assertThrows(ResponseStatusException.class, call::run).getStatusCode().value());
    }

    /** One recorded tool call. */
    private record Call(String name, Map<String, Object> args) {
    }

    /**
     * ============================================================================
     * @function: FakeMcp
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   MCPCommunication stand-in: fixed sign-in state and tool list, scripted replies, and a log
     *   of every call. Fails the test if any tool other than the two read-only ones is called.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend Bilt for tests.
     * ============================================================================
     */
    private static final class FakeMcp extends MCPCommunication {
        final boolean signedIn;
        final List<McpTool> tools;
        final Function<String, Result> replies;
        Function<Map<String, Object>, Result> availability;
        boolean unreachable;
        final List<Call> calls = new ArrayList<>();

        FakeMcp(boolean signedIn, List<McpTool> tools, Function<String, Result> replies) {
            super(null, null, null, null);
            this.signedIn = signedIn;
            this.tools = tools;
            this.replies = replies;
        }

        @Override
        public boolean biltSignedIn() {
            return signedIn;
        }

        @Override
        public Toolbox tools() {
            return new Toolbox(tools, unreachable);
        }

        @Override
        public Result call(String tool, Map<String, Object> arguments, Map<String, String> turnCache) {
            assertTrue(tool.equals("omnisearch") || tool.equals("get_reservation_availability"), tool);
            calls.add(new Call(tool, arguments));
            if (tool.equals("get_reservation_availability") && availability != null) {
                return availability.apply(arguments);
            }
            Result reply = replies.apply(tool);
            return reply != null ? reply : ok(tool, Map.of());
        }
    }
}

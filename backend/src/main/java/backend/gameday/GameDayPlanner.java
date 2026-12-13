package backend.gameday;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import backend.demo.DemoData;
import backend.gaps.GapLog;
import backend.mcp.BiltConnector;
import backend.mcp.MCPCommunication;
import backend.sports.SportsStore;

/**
 * ============================================================================
 * @file: GameDayPlanner
 * @module: gameday
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Builds a read-only game-day plan: the SIMULATED LAVA context (lava-mock gameDayContext: perks,
 *   mock dining partner, earn options, next home game) plus, when a member is signed in, REAL Bilt
 *   data: omnisearch for restaurants of the partner's cuisine near the venue, then
 *   get_reservation_availability for up to 3 of them in a dinner window before tip-off. Arguments
 *   are fitted to each tool's live input schema. At most 4 Bilt calls per plan, all read-only,
 *   through MCPCommunication (rate limit, cache, gap logging). Never books: make_reservation is not
 *   called. Works at any catalog venue: when the fan's own schedule has no game there, the plan
 *   adds "game" (the next catalog game at that venue, SIMULATED for demo-* games) and times dinner
 *   from it; without a LAVA partner at that venue (a fan_home_venue match does not count), it
 *   searches Bilt for any restaurant near the venue.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   "I'm going to the game": the fan's perks, where to eat nearby with real open tables, and
 *   what the meal earns, at any venue. The member books in the Bilt app.
 * ============================================================================
 */
@Component
public class GameDayPlanner {

    static final String SEARCH_TOOL = "omnisearch";
    static final String AVAILABILITY_TOOL = "get_reservation_availability";
    static final int MAX_RESTAURANTS = 3;
    static final int MAX_PARTY_SIZE = 20;
    private static final int SEARCH_PAGE_SIZE = 5;
    private static final int MAX_DEPTH = 8;
    private static final DateTimeFormatter BILT_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");
    private static final ZoneId EASTERN = ZoneId.of("America/New_York");
    private static final ZoneId CENTRAL = ZoneId.of("America/Chicago");
    private static final ZoneId MOUNTAIN = ZoneId.of("America/Denver");
    private static final ZoneId PACIFIC = ZoneId.of("America/Los_Angeles");
    /** States of the mock dining partners and the SIMULATED demo venues. */
    private static final Map<String, ZoneId> ZONES = Map.ofEntries(
            Map.entry("NY", EASTERN), Map.entry("NJ", EASTERN), Map.entry("MA", EASTERN), Map.entry("PA", EASTERN),
            Map.entry("FL", EASTERN), Map.entry("GA", EASTERN), Map.entry("OH", EASTERN),
            Map.entry("IN", ZoneId.of("America/Indiana/Indianapolis")), Map.entry("TX", CENTRAL),
            Map.entry("IL", CENTRAL), Map.entry("CO", MOUNTAIN), Map.entry("CA", PACIFIC), Map.entry("WA", PACIFIC));

    private final DemoData demo;
    private final MCPCommunication mcp;
    private final GapLog gaps;
    private final Clock clock;
    private final SportsStore sports;

    /**
     * ============================================================================
     * @function: GameDayPlanner
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Spring constructor; uses the UTC system clock.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    @Autowired
    public GameDayPlanner(DemoData demo, MCPCommunication mcp, GapLog gaps, SportsStore sports) {
        this(demo, mcp, gaps, Clock.systemUTC(), sports);
    }

    /**
     * ============================================================================
     * @function: GameDayPlanner (with clock)
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Test constructor with a fixed clock.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    GameDayPlanner(DemoData demo, MCPCommunication mcp, GapLog gaps, Clock clock) {
        this(demo, mcp, gaps, clock, null);
    }

    /**
     * ============================================================================
     * @function: GameDayPlanner (with clock and sports catalog)
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Full constructor; sports may be null (plans then use the fan's own games only).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    GameDayPlanner(DemoData demo, MCPCommunication mcp, GapLog gaps, Clock clock, SportsStore sports) {
        this.demo = demo;
        this.mcp = mcp;
        this.gaps = gaps;
        this.clock = clock;
        this.sports = sports;
    }

    /**
     * ============================================================================
     * @function: catalogGame
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The soonest scheduled, not-yet-started catalog game (next 30 days) whose venueName matches
     *   the venue, case-insensitive; null when none or the sports catalog is unavailable. Read-only.
     *   Imported games are real schedules; demo-* games are SIMULATED (sample/simulated true).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Lets the member plan a game day at any venue, not only their own team's arena.
     * ============================================================================
     */
    Map<String, Object> catalogGame(String venue, Instant now) {
        if (sports == null || venue == null) {
            return null;
        }
        try {
            LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
            for (Map<String, Object> g : sports.games(today, today.plusDays(30), null, null)) {
                if (venue.trim().equalsIgnoreCase(String.valueOf(g.get("venueName")))
                        && "scheduled".equals(g.get("status"))
                        && g.get("startUtc") instanceof String t && Instant.parse(t).isAfter(now)) {
                    return g;
                }
            }
        } catch (RuntimeException unavailable) {
            // No catalog yet: the plan uses the fan's own games only.
        }
        return null;
    }

    /**
     * ============================================================================
     * @function: plan
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   400 party size outside 1-20, then the lava-mock context (400 bad venue, 404 unknown fan,
     *   503 demo data off). Returns {lava (simulated context), dinner_window, restaurants (real Bilt
     *   section with its own status), booking}. Bilt problems never fail the plan: they show as
     *   restaurants.status (signed_out, no_partner, unavailable, tools_missing, error, no_matches, ok).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One answer with everything for the night, even when Bilt can't be reached.
     * ============================================================================
     */
    public Map<String, Object> plan(String lavaFanId, String venue, int partySize) {
        if (partySize < 1 || partySize > MAX_PARTY_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "partySize must be from 1 to " + MAX_PARTY_SIZE + ".");
        }
        Instant now = clock.instant();
        Map<String, Object> context = demo.run(s -> s.gameDayContext(lavaFanId, venue, now));
        HttpStatus status = DemoData.httpStatus(context);
        if (status != HttpStatus.OK) {
            throw new ResponseStatusException(status, String.valueOf(context.get("message")));
        }
        Map<String, Object> lava = new LinkedHashMap<>(context);
        lava.remove("status");
        lava.put("simulated", true);

        @SuppressWarnings("unchecked")
        Map<String, Object> partner = (Map<String, Object>) context.get("dining_partner");
        @SuppressWarnings("unchecked")
        Map<String, Object> game = (Map<String, Object>) context.get("next_home_game");
        Map<String, Object> venueGame = catalogGame((String) context.get("venue"), now);
        boolean localPartner = partner != null && "checkin_venue".equals(partner.get("matched_by"));
        ZoneId zone = localPartner || venueGame == null ? zoneFor(partner) : zoneFor(venueGame);
        Map<String, Object> window = dinnerWindow(game != null ? game
                : venueGame != null ? Map.of("date", venueGame.get("startUtc")) : null, zone, now);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("lava", lava);
        if (venueGame != null) {
            out.put("game", venueGame);
        }
        out.put("dinner_window", window);
        out.put("restaurants", realRestaurants(localPartner ? partner : null, (String) context.get("venue"), window,
                partySize, venueGame));
        Map<String, Object> booking = new LinkedHashMap<>();
        booking.put("performed", false);
        booking.put("note", "Plan only: this concierge never makes reservations. Book in the Bilt app, then pay "
                + "through checkout with one of lava.earn_options[].earn to earn at the partner.");
        out.put("booking", booking);
        return out;
    }

    /**
     * ============================================================================
     * @function: realRestaurants
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The real Bilt section. Skips Bilt entirely when signed out or when no mock partner matched.
     *   Searches once, takes up to 3 distinct merchant_catalog_ids found anywhere in the reply, and
     *   reads availability for each (a failed read stays in that restaurant's entry). Records gaps
     *   gameday.tools-missing and gameday.no-merchant-id.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Real restaurants near the arena and their open tables.
     * ============================================================================
     */
    private Map<String, Object> realRestaurants(Map<String, Object> partner, String venue, Map<String, Object> window,
                                                int partySize, Map<String, Object> venueGame) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("source", "BILT");
        out.put("simulated", false);
        if (!mcp.biltSignedIn()) {
            out.put("status", "signed_out");
            out.put("hint", "Sign in with GET /auth/login to see real restaurants and open tables near the venue.");
            return out;
        }
        if ((partner == null || "none".equals(partner.get("matched_by"))) && venueGame == null) {
            out.put("status", "no_partner");
            out.put("hint", "No dining partner near this venue, so there is no cuisine to search for.");
            return out;
        }
        MCPCommunication.Toolbox toolbox = mcp.tools();
        if (toolbox.biltUnreachable()) {
            out.put("status", "unavailable");
            return out;
        }
        Map<String, BiltConnector.McpTool> byName = new HashMap<>();
        toolbox.tools().forEach(t -> byName.put(t.name(), t));

        // A local LAVA partner sets the cuisine; otherwise any restaurant near the catalog venue.
        boolean hasPartner = partner != null && !"none".equals(partner.get("matched_by"));
        String location = hasPartner ? venue + ", " + partner.get("city") + ", " + partner.get("state")
                : venueGame.get("venueName") + ", " + venueGame.get("city") + ", " + venueGame.get("state");
        String query = hasPartner ? partner.get("cuisine") + " restaurant" : "restaurant";
        Map<String, Object> wanted = new LinkedHashMap<>();
        wanted.put("query", query);
        wanted.put("location_name", location);
        wanted.put("page_size", SEARCH_PAGE_SIZE);
        Map<String, Object> searchArgs = fit(byName.get(SEARCH_TOOL), wanted);
        if (searchArgs == null || !byName.containsKey(AVAILABILITY_TOOL)) {
            gaps.record("gameday.tools-missing", "gameday",
                    "Bilt did not offer omnisearch and get_reservation_availability with the expected arguments.");
            out.put("status", "tools_missing");
            out.put("needs", List.of(SEARCH_TOOL, AVAILABILITY_TOOL));
            return out;
        }
        out.put("searched_for", Map.of("query", query, "location_name", location));

        Map<String, String> turnCache = new HashMap<>();
        MCPCommunication.Result search = mcp.call(SEARCH_TOOL, searchArgs, turnCache);
        if (!search.ok()) {
            out.put("status", "error");
            out.put("error", search.error());
            return out;
        }
        List<Map<String, Object>> merchants = merchants(search.data());
        if (merchants.isEmpty()) {
            gaps.record("gameday.no-merchant-id", "gameday",
                    "A Bilt restaurant search near the venue returned no merchant_catalog_id to check tables with.");
            out.put("status", "no_matches");
            out.put("search_result", search.data());
            return out;
        }

        List<Map<String, Object>> restaurants = new ArrayList<>();
        for (Map<String, Object> merchant : merchants) {
            Map<String, Object> ask = new LinkedHashMap<>();
            ask.put("start_time", window.get("start"));
            ask.put("end_time", window.get("end"));
            ask.put("party_size", partySize);
            ask.put("merchant_catalog_id", merchant.get("merchant_catalog_id"));
            Map<String, Object> entry = new LinkedHashMap<>(merchant);
            Map<String, Object> args = fit(byName.get(AVAILABILITY_TOOL), ask);
            if (args == null) {
                entry.put("ok", false);
                entry.put("error", "get_reservation_availability needs arguments this plan does not have.");
            } else {
                MCPCommunication.Result availability = mcp.call(AVAILABILITY_TOOL, args, turnCache);
                entry.put("ok", availability.ok());
                entry.put(availability.ok() ? "availability" : "error",
                        availability.ok() ? availability.data() : availability.error());
            }
            restaurants.add(entry);
        }
        out.put("status", "ok");
        out.put("restaurants", restaurants);
        out.put("retrieved_at", search.retrievedAt().toString());
        return out;
    }

    /**
     * ============================================================================
     * @function: fit
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Fits arguments to a tool's live JSON Schema: drops keys the schema does not list (when it
     *   lists any), turns numbers into strings for string-typed properties, and returns null when
     *   the tool is absent or a required property is missing. Bilt does not publish these schemas.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Asks Bilt in the shape Bilt expects today.
     * ============================================================================
     */
    static Map<String, Object> fit(BiltConnector.McpTool tool, Map<String, Object> wanted) {
        if (tool == null) {
            return null;
        }
        Map<?, ?> schema = tool.inputSchema() == null ? Map.of() : tool.inputSchema();
        Map<?, ?> properties = schema.get("properties") instanceof Map<?, ?> p ? p : Map.of();
        Map<String, Object> args = new LinkedHashMap<>();
        wanted.forEach((key, value) -> {
            if (properties.isEmpty() || properties.containsKey(key)) {
                Object type = properties.get(key) instanceof Map<?, ?> prop ? prop.get("type") : null;
                args.put(key, "string".equals(type) && value instanceof Number ? value.toString() : value);
            }
        });
        if (schema.get("required") instanceof List<?> required) {
            for (Object name : required) {
                // BiltConnector fills in the status line itself
                if (!args.containsKey(String.valueOf(name)) && !String.valueOf(name).startsWith("status_message")) {
                    return null;
                }
            }
        }
        return args;
    }

    /**
     * ============================================================================
     * @function: merchants
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Walks a tool reply (maps and lists, depth at most 8) for objects carrying
     *   merchant_catalog_id or merchantCatalogId, and returns up to 3 distinct ones as
     *   {merchant_catalog_id, name}. The name is the first of name, title, merchant_name,
     *   display_name, restaurant_name.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Picks the restaurants out of Bilt's search results.
     * ============================================================================
     */
    static List<Map<String, Object>> merchants(Object data) {
        Map<String, Map<String, Object>> found = new LinkedHashMap<>();
        collect(data, found, 0);
        return new ArrayList<>(found.values());
    }

    /**
     * ============================================================================
     * @function: collect
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Recursive step of merchants; stops at 3 results or depth 8.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Plumbing.
     * ============================================================================
     */
    private static void collect(Object node, Map<String, Map<String, Object>> found, int depth) {
        if (found.size() >= MAX_RESTAURANTS || depth > MAX_DEPTH) {
            return;
        }
        if (node instanceof Map<?, ?> map) {
            Object id = map.containsKey("merchant_catalog_id") ? map.get("merchant_catalog_id") : map.get("merchantCatalogId");
            if (id != null && !id.toString().isBlank() && !found.containsKey(id.toString())) {
                Map<String, Object> merchant = new LinkedHashMap<>();
                merchant.put("merchant_catalog_id", id.toString());
                for (String key : List.of("name", "title", "merchant_name", "display_name", "restaurant_name")) {
                    if (map.get(key) instanceof String name && !name.isBlank()) {
                        merchant.put("name", name);
                        break;
                    }
                }
                found.put(id.toString(), merchant);
            }
            for (Object value : map.values()) {
                collect(value, found, depth + 1);
            }
        } else if (node instanceof List<?> list) {
            for (Object value : list) {
                collect(value, found, depth + 1);
            }
        }
    }

    /**
     * ============================================================================
     * @function: dinnerWindow
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   3 h to 1 h before the next home game's tip-off; if there is none, or that window has
     *   ended, from the next quarter hour at least 30 min from now for 2 h. Times in the venue's
     *   zone as yyyy-MM-dd'T'HH:mm:ssXXX (an untested guess at Bilt's format).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Dinner before the game, or soon if there is no game.
     * ============================================================================
     */
    static Map<String, Object> dinnerWindow(Map<String, Object> game, ZoneId zone, Instant now) {
        Instant start = null;
        Instant end = null;
        String basedOn = "next_home_game";
        if (game != null && game.get("date") instanceof String date) {
            try {
                Instant tipOff = Instant.parse(date);
                start = tipOff.minus(Duration.ofHours(3));
                end = tipOff.minus(Duration.ofHours(1));
            } catch (DateTimeParseException ignored) {
                // falls through to "soon"
            }
        }
        if (end == null || !end.isAfter(now)) {
            Instant soon = now.plus(Duration.ofMinutes(30)).truncatedTo(ChronoUnit.MINUTES);
            long minute = soon.atZone(zone).getMinute();
            start = minute % 15 == 0 ? soon : soon.plus(Duration.ofMinutes(15 - minute % 15));
            end = start.plus(Duration.ofHours(2));
            basedOn = "now";
        } else if (start.isBefore(now)) {
            start = now.truncatedTo(ChronoUnit.MINUTES);
        }
        Map<String, Object> window = new LinkedHashMap<>();
        window.put("start", BILT_TIME.format(start.atZone(zone)));
        window.put("end", BILT_TIME.format(end.atZone(zone)));
        window.put("zone", zone.getId());
        window.put("based_on", basedOn);
        return window;
    }

    /**
     * ============================================================================
     * @function: zoneFor
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Time zone from the dining partner's state (NY, FL, TX, CA), else UTC.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Dinner times in the arena's local time.
     * ============================================================================
     */
    static ZoneId zoneFor(Map<String, Object> partner) {
        Object state = partner == null ? null : partner.get("state");
        return ZONES.getOrDefault(String.valueOf(state), ZoneId.of("UTC"));
    }
}

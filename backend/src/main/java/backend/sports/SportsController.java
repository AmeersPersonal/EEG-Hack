package backend.sports;

import backend.demo.DemoData;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.time.*;
import java.util.*;

/**
 * ============================================================================
 * @file: SportsController.java
 * @module: sports
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Serves public cache views and demo team schedules over local HTTP.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Lets the concierge look up a sporting event.
 * ============================================================================
 */
@RestController
public class SportsController {
    private final SportsStore store;
    private final DemoData demo;
    private final SportsRefresher refresher;

    /**
     * ============================================================================
     * @function: SportsController
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Injects the sports reader and existing demo service.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Keeps member data separate from public games.
     * ============================================================================
     */
    SportsController(SportsStore store, DemoData demo, SportsRefresher refresher) {
        this.store = store;
        this.demo = demo;
        this.refresher = refresher;
    }

    /**
     * ============================================================================
     * @function: refreshStatus
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /sports/refresh. Returns SportsRefresher.status(): running flag,
     *   timestamps, per-run exit codes and database path. No network calls.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows when the sports data was last updated and whether it worked.
     * ============================================================================
     */
    @GetMapping("/sports/refresh")
    Map<String,Object> refreshStatus() {
        return refresher.status();
    }

    /**
     * ============================================================================
     * @function: refresh
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /sports/refresh. Starts a background scrape with the configured runs
     *   and returns 202 + status. 409 if one is already running or none is configured.
     *   The server binds to loopback only, so this is a local testing hook.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Lets a developer re-pull public sports data without restarting the backend.
     * ============================================================================
     */
    @PostMapping("/sports/refresh")
    org.springframework.http.ResponseEntity<Map<String,Object>> refresh() {
        if (!refresher.start()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A refresh is already running or no runs are configured");
        }
        return org.springframework.http.ResponseEntity.accepted().body(refresher.status());
    }

    /**
     * ============================================================================
     * @function: games
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Filters an inclusive 61-day maximum by league and team.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Finds home and away matchups.
     * ============================================================================
     */
    @GetMapping("/sports/games")
    List<Map<String,Object>> games(@RequestParam(required=false) LocalDate from,
                                   @RequestParam(required=false) LocalDate to,
                                   @RequestParam(required=false) String league,
                                   @RequestParam(required=false) String team) {
        LocalDate start = from == null ? LocalDate.now(ZoneOffset.UTC).minusDays(1) : from;
        return store.games(start, to == null ? start.plusDays(30) : to, league, team);
    }

    /**
     * ============================================================================
     * @function: game
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Reads a single match by provider-prefixed ID.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows game details.
     * ============================================================================
     */
    @GetMapping("/sports/games/{id}")
    Map<String,Object> game(@PathVariable String id) {
        return store.detail(id);
    }

    /**
     * ============================================================================
     * @function: venue
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Loads a venue and its optional guide and dining snapshots.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows places around the stadium.
     * ============================================================================
     */
    @GetMapping("/sports/venues/{id}")
    Map<String,Object> venue(@PathVariable String id) {
        return store.venue(id);
    }

    /**
     * ============================================================================
     * @function: schedule
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Uses the demo profile team and league only. Unknown profiles return 404.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows games for a fictional fan without implying attendance.
     * ============================================================================
     */
    @GetMapping("/demo/fans/{fanId}/games")
    Map<String,Object> schedule(@PathVariable String fanId, @RequestParam(required=false) LocalDate from,
                                @RequestParam(required=false) LocalDate to) {
        var profile = demo.run(s -> s.getFanProfile(fanId));
        if (!(profile.get("team") instanceof String team) || !(profile.get("league") instanceof String league)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown fan or team");
        }
        return Map.of("simulatedFan", true, "team", team, "league", league,
                "games", games(from, to, league, team));
    }
}

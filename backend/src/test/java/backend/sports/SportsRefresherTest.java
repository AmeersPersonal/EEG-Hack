package backend.sports;

import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ============================================================================
 * @file: SportsRefresherTest.java
 * @module: sports
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Offline tests for SportsRefresher with a fake importer: run parsing, --db
 *   pinning, exit-code outcomes, crash isolation and the disabled-startup path.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proves the startup sports refresh reports results correctly without
 *   touching real websites.
 * ============================================================================
 */
class SportsRefresherTest {

    /**
     * ============================================================================
     * @function: parsesRuns
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   ';' separates runs, whitespace separates args, blanks are dropped.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The refresh setting is read as intended.
     * ============================================================================
     */
    @Test
    void parsesRuns() {
        assertEquals(List.of(List.of("nba", "mlb"), List.of("tickets", "--league", "MLB")),
                SportsRefresher.parseRuns(" nba  mlb ;; tickets --league MLB ;"));
        assertTrue(SportsRefresher.parseRuns("").isEmpty());
    }

    /**
     * ============================================================================
     * @function: runsEachImportAgainstSharedDb
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Each run gets --db <shared path>; exit 0/1/crash map to ok/partial/failed
     *   and a crash does not stop later runs.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One broken source never blocks the others from updating.
     * ============================================================================
     */
    @Test
    void runsEachImportAgainstSharedDb() {
        var calls = new CopyOnWriteArrayList<List<String>>();
        var refresher = new SportsRefresher(true, "mlb;guide;food", "/tmp/x/sports.db", args -> {
            calls.add(List.of(args));
            return switch (args[0]) {
                case "mlb" -> 0;
                case "guide" -> 1;
                default -> throw new IllegalStateException("boom");
            };
        });
        refresher.refresh();

        // The refresher pins an absolute path; on Windows "/tmp/x" becomes "C:\tmp\x".
        String expectedDb = java.nio.file.Path.of("/tmp/x/sports.db").toAbsolutePath().normalize().toString();
        assertEquals(List.of("mlb", "--db", expectedDb), calls.get(0));
        assertEquals(3, calls.size());
        var status = refresher.status();
        assertEquals(false, status.get("running"));
        assertNotNull(status.get("finishedAt"));
        @SuppressWarnings("unchecked")
        var results = (List<Map<String,Object>>) status.get("results");
        assertEquals(List.of("ok", "partial", "failed"), results.stream().map(r -> r.get("outcome")).toList());
    }

    /**
     * ============================================================================
     * @function: disabledDoesNothing
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   on-startup=false never calls the importer; no runs means start() is false.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Turning the refresh off really turns it off.
     * ============================================================================
     */
    @Test
    void disabledDoesNothing() {
        var refresher = new SportsRefresher(false, "mlb", "", args -> { throw new AssertionError("called"); });
        refresher.onReady();
        assertNull(refresher.status().get("startedAt"));
        assertFalse(new SportsRefresher(true, " ", "", args -> 0).start());
    }
}

package backend.sports;

import com.example.lavamock.sports.SportsPaths;
import com.example.lavamock.sports.importer.SportsImport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * ============================================================================
 * @file: SportsRefresher.java
 * @module: sports
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Runs LAVA's public sports importer (SportsImport, the same code as
 *   `lava-mock.jar collect`) in one background daemon thread. It runs once when
 *   the app is ready (sports.refresh.on-startup) and again on demand. Writes go to
 *   the same sports.db that SportsStore reads. Only one refresh runs at a time.
 *   Keys are read by the importer from env or lava-mock/.env and never logged.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Starting the backend locally pulls fresh game schedules, ticket links, venue
 *   guides and nearby food, so the demo shows current public sports information.
 * ============================================================================
 */
@Component
public class SportsRefresher {
    private static final Logger log = LoggerFactory.getLogger(SportsRefresher.class);

    private final boolean onStartup;
    private final List<List<String>> runs;
    private final String db;
    private final Function<String[], Integer> importer;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sports-refresh");
        t.setDaemon(true);
        return t;
    });

    private boolean running;
    private Instant startedAt;
    private Instant finishedAt;
    private List<Map<String,Object>> results = List.of();

    /**
     * ============================================================================
     * @function: SportsRefresher
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Reads sports.refresh.on-startup, sports.refresh.runs (';'-separated importer
     *   argument lists) and SPORTS_DB_PATH, resolved exactly like SportsStore so the
     *   importer writes the database the HTTP routes read.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Lets developers choose whether and what to refresh when the backend starts.
     * ============================================================================
     */
    @Autowired
    public SportsRefresher(@Value("${sports.refresh.on-startup:false}") boolean onStartup,
                           @Value("${sports.refresh.runs:}") String runs,
                           @Value("${SPORTS_DB_PATH:}") String dbOverride) {
        this(onStartup, runs, dbOverride, SportsImport::run);
    }

    /**
     * ============================================================================
     * @function: SportsRefresher (testable)
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Same as above with an injectable importer, so tests never touch the network.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Keeps automated tests offline.
     * ============================================================================
     */
    SportsRefresher(boolean onStartup, String runs, String dbOverride, Function<String[], Integer> importer) {
        this.onStartup = onStartup;
        this.runs = parseRuns(runs);
        this.db = SportsPaths.database(dbOverride).toAbsolutePath().normalize().toString();
        this.importer = importer;
    }

    /**
     * ============================================================================
     * @function: parseRuns
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Splits "nba mlb;tickets --league MLB" into argument lists, skipping blanks.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Turns the refresh setting into the list of imports to run.
     * ============================================================================
     */
    static List<List<String>> parseRuns(String spec) {
        var out = new ArrayList<List<String>>();
        if (spec == null) return out;
        for (String run : spec.split(";")) {
            var args = Arrays.stream(run.trim().split("\\s+")).filter(a -> !a.isBlank()).toList();
            if (!args.isEmpty()) out.add(args);
        }
        return out;
    }

    /**
     * ============================================================================
     * @function: onReady
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   On ApplicationReadyEvent, starts a background refresh when enabled. The
     *   server is already accepting requests, and serves the previous snapshot (or
     *   503) until the import commits.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The site comes up right away and the sports data updates a few seconds later.
     * ============================================================================
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        // Says which mode is configured, never the key itself.
        log.info("Sports import: String Fetch {} (STRING_API_KEY {}), NBA schedules {} (BALLDONTLIE_API_KEY {})."
                        + " A keyless String quota error falls back to direct page requests.",
                SportsImport.configuredStringMode(),
                "keyed".equals(SportsImport.configuredStringMode()) ? "set" : "not set",
                SportsImport.nbaKeyConfigured() ? "on" : "off (seeded SIMULATED demo games if none in range)",
                SportsImport.nbaKeyConfigured() ? "set" : "not set");
        if (!onStartup) return;
        log.info("Refreshing public sports data in the background (sports.refresh.on-startup=true)");
        start();
    }

    /**
     * ============================================================================
     * @function: start
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Queues one refresh of every configured run. Returns false (and does nothing)
     *   when a refresh is already running or no runs are configured.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Starts a refresh, unless one is already in progress.
     * ============================================================================
     */
    public synchronized boolean start() {
        if (running || runs.isEmpty()) return false;
        running = true;
        startedAt = Instant.now();
        finishedAt = null;
        results = List.of();
        worker.submit(this::refresh);
        return true;
    }

    /**
     * ============================================================================
     * @function: refresh
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Runs each argument list through the importer with --db pinned to the shared
     *   database. Exit 0 = all tasks ok, 1 = some tasks failed (others committed),
     *   2 = bad arguments/setup. Per-task detail is printed by the importer to stderr.
     *   Unexpected exceptions are recorded as exit 2 and never stop later runs.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Pulls each kind of public sports data and notes which ones worked.
     * ============================================================================
     */
    void refresh() {
        var done = new ArrayList<Map<String,Object>>();
        try {
            for (List<String> run : runs) {
                var args = new ArrayList<>(run);
                if (!args.contains("--db")) { args.add("--db"); args.add(db); }
                int exit;
                try {
                    exit = importer.apply(args.toArray(String[]::new));
                } catch (RuntimeException e) {
                    log.warn("Sports refresh '{}' crashed ({})", String.join(" ", run), e.getClass().getSimpleName());
                    exit = 2;
                }
                String outcome = exit == 0 ? "ok" : exit == 1 ? "partial" : "failed";
                log.info("Sports refresh '{}': {} (exit {})", String.join(" ", run), outcome, exit);
                done.add(Map.of("args", String.join(" ", run), "exit", exit, "outcome", outcome));
            }
        } finally {
            synchronized (this) {
                results = List.copyOf(done);
                finishedAt = Instant.now();
                running = false;
            }
        }
    }

    /**
     * ============================================================================
     * @function: status
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Snapshot of the last or current refresh: running, timestamps, per-run exit
     *   codes, configured runs and the database path. No keys or provider payloads.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows whether the sports data is fresh and which sources worked.
     * ============================================================================
     */
    public synchronized Map<String,Object> status() {
        var out = new LinkedHashMap<String,Object>();
        out.put("running", running);
        out.put("onStartup", onStartup);
        out.put("startedAt", startedAt == null ? null : startedAt.toString());
        out.put("finishedAt", finishedAt == null ? null : finishedAt.toString());
        out.put("runs", runs.stream().map(r -> String.join(" ", r)).toList());
        out.put("results", results);
        out.put("database", db);
        out.put("stringMode", SportsImport.configuredStringMode());
        out.put("stringLastRun", SportsImport.lastStringMode);
        out.put("nbaKeyConfigured", SportsImport.nbaKeyConfigured());
        return out;
    }

    /**
     * ============================================================================
     * @function: shutdown
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Interrupts an in-flight import on context close; the importer rolls back
     *   the current task.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Stopping the backend never leaves half-written sports data.
     * ============================================================================
     */
    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }
}

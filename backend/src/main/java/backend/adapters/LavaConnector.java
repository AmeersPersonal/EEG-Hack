package backend.adapters;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.time.*;
import backend.sports.SportsStore;
import org.springframework.web.server.ResponseStatusException;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * ============================================================================
 * @file: LavaConnector
 * @module: adapters
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Reads upcoming public games or the labeled classpath examples.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Shows how LAVA events and venues would appear in a member's plans (demo data).
 * ============================================================================
 */
@Component
public class LavaConnector {

    /**
     * ============================================================================
     * @function: Event
     * @module: adapters
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One event record; sample is always true for bundled data.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   An event a member could attend.
     * ============================================================================
     */
    public record Event(String id, String name, String venue, String city, String date, String perk, boolean sample) {
    }

    private final List<Event> events;
    private final SportsStore sports;

    /**
     * ============================================================================
     * @function: LavaConnector
     * @module: adapters
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Reads the sample file once; fails startup if it is unreadable.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Loads the demo events.
     * ============================================================================
     */
    public LavaConnector(SportsStore sports) {
        this.sports = sports;
        try (InputStream in = new ClassPathResource("lava-sample.json").getInputStream()) {
            events = JsonMapper.builder().build().readValue(in, new TypeReference<List<Event>>() {
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * ============================================================================
     * @function: events
     * @module: adapters
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Fresh scheduled games with mapped locations, or bundled examples when unavailable or none match.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   What is on.
     * ============================================================================
     */
    public List<Event> events() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        Instant now = Instant.now();
        try {
            List<Event> upcoming = sports.games(today.minusDays(1), today.plusDays(30), null, null).stream()
                    .filter(g -> "scheduled".equals(g.get("status")) && Boolean.FALSE.equals(g.get("stale")))
                    .filter(g -> g.get("startUtc") instanceof String t && Instant.parse(t).isAfter(now))
                    .filter(g -> g.get("venueId") != null)
                    .map(g -> new Event((String) g.get("id"), g.get("away") + " at " + g.get("home"),
                            (String) g.get("venueName"), (String) g.get("city"), (String) g.get("date"),
                            "assumed_home".equals(g.get("venueBasis")) ? "Home venue unconfirmed" : "", false))
                    .toList();
            // An import can succeed yet hold no upcoming games (no NBA key, MLB off-season)
            return upcoming.isEmpty() ? List.copyOf(events) : upcoming;
        } catch (ResponseStatusException unavailable) {
            return List.copyOf(events);
        }
    }
}

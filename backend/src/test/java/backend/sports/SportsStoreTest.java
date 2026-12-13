package backend.sports;

import backend.adapters.LavaConnector;
import backend.demo.DemoData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import java.nio.file.*;
import java.sql.DriverManager;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * ============================================================================
 * @file: SportsStoreTest.java
 * @module: sports
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Uses temporary SQLite and copied demo seeds.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Protects the demo while checking game results.
 * ============================================================================
 */
class SportsStoreTest {
    @TempDir Path dir;

    /**
     * ============================================================================
     * @function: publicGameJoinsDemoTeamWithoutModifyingFan
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Exercises fallback, filters, ticket expiry and seed integrity.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Checks that a team schedule never alters a fan account.
     * ============================================================================
     */
    @Test void publicGameJoinsDemoTeamWithoutModifyingFan() throws Exception {
        for (String file : List.of("bilt_identity.sql", "lava_fans.json"))
            Files.copy(Path.of("../mock-data", file), dir.resolve(file));
        var store = new SportsStore(dir.resolve("sports.db").toString());
        var events = new LavaConnector(store);
        assertTrue(events.events().getFirst().sample());
        var date = LocalDate.now(ZoneOffset.UTC).plusDays(1);
        var now = Instant.now().getEpochSecond();
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("sports.db"));
             var s = db.createStatement()) {
            s.execute("CREATE TABLE games(id,league,day,venue_id,body,observed)");
            s.execute("CREATE TABLE venues(id,body)");
            s.execute("CREATE TABLE tickets(game_id,body,observed)");
            s.execute("CREATE TABLE enrichment(venue_id,kind,body,observed)");
            s.execute("""
                    INSERT INTO games VALUES('nba-1','NBA','%s','msg',
                    '{"id":"nba-1","home":"New York Knicks","away":"Miami Heat","venueId":"msg",
                    "date":"%s","startUtc":"%sT17:00:00Z","status":"scheduled"}',%d)
                    """.formatted(date,date,date,now));
            s.execute("INSERT INTO venues VALUES ('msg','{\"venue\":\"Garden\",\"city\":\"New York\"}')");
            s.execute("INSERT INTO enrichment VALUES ('msg','food','{\"items\":[1]}'," + now + ")");
            s.execute("INSERT INTO tickets VALUES ('nba-1','{\"priceRanges\":[1]}'," + (now-4000) + ")");
        }
        var api = new SportsController(store, new DemoData(true, dir.toString()),
                new SportsRefresher(false, "", dir.resolve("sports.db").toString(), args -> 0));
        assertEquals(1, ((List<?>)api.schedule("LVA-2003", date, date).get("games")).size());
        assertEquals(0, ((List<?>)api.schedule("LVA-2002", date, date).get("games")).size());
        assertThrows(ResponseStatusException.class, () -> api.schedule("absent", date, date));
        assertEquals("Garden", events.events().getFirst().venue());
        assertFalse(events.events().getFirst().sample());
        var detail = api.game("nba-1");
        assertTrue(((Map<?,?>)detail.get("venue")).containsKey("food"));
        assertFalse(((List<?>)detail.get("tickets")).getFirst().toString().contains("priceRanges"));
        assertThrows(ResponseStatusException.class, () -> api.games(date,date.plusDays(61),null,null));
        assertEquals(-1, Files.mismatch(dir.resolve("lava_fans.json"),dir.resolve("lava_fans.local.json")));
    }
}

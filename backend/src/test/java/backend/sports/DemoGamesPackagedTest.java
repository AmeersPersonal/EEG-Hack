package backend.sports;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.example.lavamock.sports.SportsCatalog;
import com.example.lavamock.sports.importer.SportsImport;

/**
 * ============================================================================
 * @file: DemoGamesPackagedTest
 * @module: sports
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Runs the importer's "demo" task from the backend classpath (no network) into a temp SQLite
 *   file and reads 8 games per league back. Fails if pom.xml stops packaging demo-games.json.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   The SIMULATED demo games used to test trips always ship with the app.
 * ============================================================================
 */
class DemoGamesPackagedTest {
    @TempDir
    Path tmp;

    @Test
    void demoTaskSeedsEightGamesPerLeague() {
        Path db = tmp.resolve("sports.db");
        assertEquals(0, SportsImport.run(new String[] {"demo", "--db", db.toString()}));
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        var catalog = new SportsCatalog(db);
        for (String league : new String[] {"NBA", "MLB", "NFL", "NHL", "MLS"}) {
            assertEquals(8, catalog.games(today, today.plusDays(30), league, null).size(), league);
        }
    }
}

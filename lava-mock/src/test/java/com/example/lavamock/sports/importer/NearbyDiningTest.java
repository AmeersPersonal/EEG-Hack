/* SIMULATED / MOCK DATA: tests for the fictional restaurants near each venue. */
package com.example.lavamock.sports.importer;

import com.example.lavamock.sports.NearbyDining;
import org.junit.jupiter.api.Test;
import java.util.*;
import static com.example.lavamock.sports.importer.SportsImport.JSON;
import static org.junit.jupiter.api.Assertions.*;

class NearbyDiningTest {
    @Test void everyDemoVenueGetsThreeToFiveCloseRestaurantsBeforeAndAfter() throws Exception {
        List<String> ids = new ArrayList<>(List.of("us-nyc-msg", "us-mia-kaseya", "us-dal-aac", "us-la-crypto"));
        try (var in = getClass().getResourceAsStream("/demo-games.json")) {
            for (var v : JSON.readTree(in).get("venues")) ids.add(v.get("id").asString());
        }
        for (String id : ids) {
            var list = NearbyDining.forVenue(id, id);
            assertTrue(list.size() >= 3 && list.size() <= 5, id + " " + list.size());
            assertEquals(list, NearbyDining.forVenue(id, id), "deterministic");
            assertEquals(list.size(), new HashSet<>(list.stream().map(r -> r.get("name")).toList()).size(), id);
            var bestFor = list.stream().map(r -> r.get("best_for")).toList();
            assertTrue(bestFor.contains("pre-game") && bestFor.contains("post-game"), id + " " + bestFor);
            for (var r : list) {
                int walk = (int) r.get("walk_minutes");
                assertTrue(walk >= 2 && walk <= 8, id + " walk " + walk);
                assertEquals(true, r.get("simulated"));
            }
        }
    }
}

/* SIMULATED / MOCK DATA: tests for labeled simulated LAVA prices and the demo game fallback. */
package com.example.lavamock.sports.importer;

import com.example.lavamock.sports.LavaPrices;
import com.example.lavamock.sports.SportsCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import static com.example.lavamock.sports.importer.SportsImport.JSON;
import static org.junit.jupiter.api.Assertions.*;

class LavaPricesTest {
    @TempDir Path tmp;
    private final JsonNode arena = JSON.readTree("""
            {"id":"us-nyc-msg","team":"New York Knicks","venue":"Garden","city":"New York",
             "zone":"America/New_York","lat":40.7505,"lon":-73.9934}
            """);

    @Test void ticketPricesAreDeterministicAndInLeagueRange() {
        LocalDate today = LocalDate.parse("2026-12-13");
        for (int i = 0; i < 200; i++) {
            LocalDate day = today.plusDays(i % 30);
            long nba = LavaPrices.ticketCents("nba-" + i, "NBA", "us-nyc-msg", day, today);
            assertEquals(nba, LavaPrices.ticketCents("nba-" + i, "NBA", "us-nyc-msg", day, today));
            assertTrue(nba >= 4500 && nba <= 25000, "NBA " + nba);
            assertEquals(0, nba % 100);
            long mlb = LavaPrices.ticketCents("mlb-" + i, "MLB", "mlb-1", day, today);
            assertTrue(mlb >= 1500 && mlb <= 12000, "MLB " + mlb);
        }
        var label = LavaPrices.label(9900, "simulated", null);
        assertEquals(true, label.get("simulated"));
        assertEquals("simulated", label.get("price_source"));
        assertTrue(LavaPrices.itemCents("x", "Club lounge pass") >= 6000);
    }

    @Test void parsesVisibleFromPricesOnly() {
        assertEquals(Optional.of(4500L), VenuePages.from("Knicks tickets from $45"));
        assertEquals(Optional.of(1999L), VenuePages.from("From $19.99 per seat"));
        assertEquals(Optional.empty(), VenuePages.from("More Options"));
    }

    @Test void demoGamesGiveEightPricedGamesPerLeagueInEightStates() throws Exception {
        Path file = tmp.resolve("sports.db");
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        long now = Instant.now().getEpochSecond();
        List<JsonNode> arenas;
        try (var in = getClass().getResourceAsStream("/venues.json")) {
            arenas = JSON.readValue(in, new tools.jackson.core.type.TypeReference<List<JsonNode>>() {});
        }
        try (var writer = new SportsWriter(file, arenas)) {
            int seeded = writer.demoGames(today, today.plusDays(30), now, true);
            writer.finish("demo", seeded, now);
            assertEquals(40, seeded);
            assertEquals(40, writer.demoGames(today, today.plusDays(30), now, true), "same ids, replaced");
            writer.finish("demo", 40, now);
            writer.enrich("us-nyc-msg", "guide", JSON.valueToTree(Map.of("source", "https://example.test",
                    "items", List.of(Map.of("kind", "concession", "name", "Burger Stand")))), now);
            writer.finish("guide", 1, now);
        }
        var catalog = new SportsCatalog(file);
        for (String league : List.of("NBA", "MLB", "NFL", "NHL", "MLS")) {
            var games = catalog.games(today, today.plusDays(30), league, null);
            assertEquals(8, games.size(), league);
            assertEquals(8, new HashSet<>(games.stream().map(g -> g.get("state")).toList()).size(), league + " states");
            assertTrue(games.stream().allMatch(g -> g.get("venueAddress") != null && g.get("city") != null), league);
        }
        var games = catalog.games(today, today.plusDays(30), null, null);
        assertTrue(games.stream().filter(g -> "NFL".equals(g.get("league")))
                .allMatch(g -> LocalDate.parse((String) g.get("date")).getDayOfWeek() == DayOfWeek.SUNDAY));
        for (var game : games) {
            assertEquals(true, game.get("sample"));
            assertEquals(true, game.get("simulated"));
            @SuppressWarnings("unchecked") var price = (Map<String, Object>) game.get("ticketPrice");
            assertEquals("simulated", price.get("price_source"));
            assertEquals(true, price.get("simulated"));
            assertTrue(((Number) price.get("price_cents")).longValue() >= 1500);
        }
        @SuppressWarnings("unchecked") var prices = (List<Map<String, Object>>) catalog.venue("us-nyc-msg").get("prices");
        assertEquals(Set.of("concession", "lounge_pass"), new HashSet<>(prices.stream().map(p -> p.get("kind")).toList()));
    }
}

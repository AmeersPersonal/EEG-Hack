/*
 * SIMULATED / MOCK DATA: fictional people, example.com emails, no real credentials.
 * The read-only game-day context. Rates are MADE UP.
 *
 *   cd lava-mock && ./mvnw test
 *
 * Works on temp copies of mock-data/, with a fixed "now" so the next game does not depend on today.
 */
package com.example.lavamock;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import tools.jackson.databind.json.JsonMapper;

class GameDayContextTest {

    private static final Instant NOW = Instant.parse("2026-12-12T15:00:00Z");

    @TempDir
    Path tmp;

    private final JsonMapper jackson = JsonMapper.builder().build();
    private LavaService service;
    private Map<String, SyncToolSpecification> tools;

    @BeforeEach
    void setUp() throws Exception {
        Path repoData = findRepoMockData();
        Files.copy(repoData.resolve(DataPaths.SQL_FILE), tmp.resolve(DataPaths.SQL_FILE));
        Files.copy(repoData.resolve(DataPaths.JSON_FILE), tmp.resolve(DataPaths.JSON_FILE));
        service = LavaService.open(DataPaths.inDirectory(tmp), jackson);
        tools = new LinkedHashMap<>();
        for (SyncToolSpecification spec : LavaMockServer.toolSpecs(service, new JacksonMcpJsonMapper(jackson), jackson)) {
            tools.put(spec.tool().name(), spec);
        }
    }

    @Test
    void linkedFanGetsBothEarnOptionsAndNextGame() throws Exception {
        byte[] before = Files.readAllBytes(tmp.resolve(DataPaths.JSON_LOCAL_FILE));
        Map<String, Object> r = service.gameDayContext("LVA-2003", " madison square garden ", NOW);
        assertEquals("ok", r.get("status"));
        assertEquals("madison square garden", r.get("venue")); // trimmed, matched case-insensitively
        assertEquals("MOCK-NYK-1225", ((Map<?, ?>) r.get("next_home_game")).get("game_id"));
        assertEquals("DP-NYC-01", ((Map<?, ?>) r.get("dining_partner")).get("partner_id"));
        assertEquals(3, ((List<?>) r.get("qualifying_offers")).size()); // Season Ticket: one offer per tier

        List<?> options = (List<?>) r.get("earn_options");
        assertEquals(2, options.size());
        Map<?, ?> bilt = (Map<?, ?>) options.get(0);
        Map<?, ?> lava = (Map<?, ?>) options.get(1);
        assertEquals("BILT", bilt.get("program"));
        assertEquals(2.5, ((Number) bilt.get("points_per_dollar")).doubleValue());
        assertEquals("KnicksPoints", lava.get("currency"));
        assertEquals(12.5, ((Number) lava.get("points_per_dollar")).doubleValue());
        assertEquals(Map.of("lavaFanId", "LVA-2003", "diningPartnerId", "DP-NYC-01", "program", "LAVA"),
                lava.get("earn"));

        // Read-only: no check-in was recorded.
        assertArrayEquals(before, Files.readAllBytes(tmp.resolve(DataPaths.JSON_LOCAL_FILE)));
    }

    @Test
    void unlinkedFanGetsTeamPointsOnly() {
        Map<String, Object> r = service.gameDayContext("LVA-2004", "Crypto.com Arena", NOW);
        List<?> options = (List<?>) r.get("earn_options");
        assertEquals(1, options.size());
        assertEquals("LAVA", ((Map<?, ?>) options.get(0)).get("program"));
        assertEquals(30.0, ((Number) ((Map<?, ?>) options.get(0)).get("points_per_dollar")).doubleValue()); // 15 x 2
        assertEquals(false, ((Map<?, ?>) r.get("bilt_rewards")).get("eligible"));
    }

    @Test
    void nextGameSkipsPastGamesAndOtherVenues() {
        // After the Dec 25 game, the next Knicks home game is Jan 13.
        Map<String, Object> later = service.gameDayContext("LVA-2003", "Madison Square Garden",
                Instant.parse("2026-12-26T00:00:00Z"));
        assertEquals("MOCK-NYK-0112", ((Map<?, ?>) later.get("next_home_game")).get("game_id"));
        // An away venue: no home game there, and the partner falls back to the fan's home venue.
        Map<String, Object> away = service.gameDayContext("LVA-2003", "TD Garden", NOW);
        assertNull(away.get("next_home_game"));
        assertEquals("fan_home_venue", ((Map<?, ?>) away.get("dining_partner")).get("matched_by"));
        assertFalse(((List<?>) away.get("earn_options")).isEmpty());
    }

    @Test
    void errorsAndToolShape() {
        assertEquals("fan_not_found", service.gameDayContext("LVA-9999", "Kaseya Center", NOW).get("reason"));
        assertEquals("missing_argument", service.gameDayContext("LVA-2001", " ", NOW).get("reason"));
        assertEquals("invalid_venue", service.gameDayContext("LVA-2001", "x".repeat(201), NOW).get("reason"));

        @SuppressWarnings("unchecked")
        Map<String, Object> viaTool = (Map<String, Object>) tools.get("get_game_day_context").callHandler()
                .apply(null, CallToolRequest.builder("get_game_day_context")
                        .arguments(Map.of("lava_fan_id", "LVA-2001", "venue", "Kaseya Center")).build())
                .structuredContent();
        assertEquals("ok", viaTool.get("status"));
        assertEquals(true, viaTool.get("read_only"));
        assertTrue(viaTool.containsKey("data_notice"));
    }

    private static Path findRepoMockData() {
        for (String candidate : new String[] {"../mock-data", "mock-data"}) {
            Path p = Paths.get(candidate).toAbsolutePath().normalize();
            if (Files.isRegularFile(p.resolve(DataPaths.SQL_FILE))) {
                return p;
            }
        }
        throw new IllegalStateException("mock-data/ not found from " + Paths.get("").toAbsolutePath());
    }
}

/* LAVA public sports data. SIMULATED / MOCK DATA remains in the fan service. */
package com.example.lavamock.sports.importer;

import java.time.*;
import java.util.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import static com.example.lavamock.sports.importer.SportsImport.JSON;

/** Map provider records to the SQLite format used by the concierge. */
final class Schedules {
    static final String NBA = "https://api.balldontlie.io/v1/games";
    static final String MLB = "https://statsapi.mlb.com/api/v1/schedule";

    record Fixture(ObjectNode game, ObjectNode venue) {}

    static List<Fixture> nba(SportsHttp http, LocalDate start, LocalDate end, String key,
                              List<JsonNode> arenas) throws Exception {
        if (key.isBlank()) throw new IllegalArgumentException("BALLDONTLIE_API_KEY required");
        Map<String,String> params = new HashMap<>(Map.of("start_date", start.toString(),
                "end_date", end.toString(), "per_page", "100"));
        var seen = new HashSet<String>();
        List<Fixture> output = new ArrayList<>();
        while (true) {
            JsonNode page = http.json(NBA, params, key);
            for (JsonNode row : array(page.required("data"))) {
                String home = row.at("/home_team/full_name").requireNonNull().asString();
                String away = row.at("/visitor_team/full_name").requireNonNull().asString();
                boolean neutral = row.path("neutral_site").asBoolean(false);
                JsonNode site = neutral ? null : arenas.stream()
                        .filter(v -> home.equals(v.get("team").asString())).findFirst().orElse(null);
                String raw = row.required("status").asString();
                String state = row.path("status_state").asString(raw.startsWith("Final") ? "final" : "unknown");
                boolean scored = Set.of("final","in_progress","suspended").contains(state);
                var game = game("NBA", row.required("id"), row, home, away, row.get("datetime"),
                        row.required("date"), raw, state, site);
                game.set("homeScore", scored ? row.get("home_team_score") : null);
                game.set("awayScore", scored ? row.get("visitor_team_score") : null);
                game.set("period", row.get("period"));
                game.set("clock", row.get("time"));
                game.put("neutralSite", neutral);
                game.put("venueBasis", site == null ? "unknown" : "assumed_home");
                output.add(new Fixture(game, null));
            }
            String cursor = page.required("meta").path("next_cursor").asString(null);
            if (cursor == null) return output;
            if (!seen.add(cursor) || seen.size() > 30) throw new IllegalArgumentException("Invalid NBA cursor");
            params.put("cursor", cursor);
        }
    }

    static List<Fixture> mlb(SportsHttp http, LocalDate start, LocalDate end) throws Exception {
        var response = http.json(MLB, Map.of("sportId","1", "startDate",start.toString(),
                "endDate",end.toString(), "hydrate","venue(location,timezone)"), "");
        List<Fixture> output = new ArrayList<>();
        for (JsonNode day : array(response.required("dates"))) {
            for (JsonNode row : array(day.required("games"))) {
                var v = row.required("venue");
                var venue = JSON.createObjectNode().put("id", "mlb-" + v.required("id").asString())
                        .put("venue", v.required("name").asString()).put("source", MLB);
                var loc = v.path("location");
                venue.set("city", loc.get("city"));
                venue.set("address", loc.get("address1"));
                venue.set("zone", v.path("timeZone").get("id"));
                venue.set("lat", loc.path("defaultCoordinates").get("latitude"));
                venue.set("lon", loc.path("defaultCoordinates").get("longitude"));
                var status = row.required("status");
                String raw = status.required("detailedState").asString();
                String state = switch (status.path("abstractGameState").asString("")) {
                    case "Final" -> "final";
                    case "Live" -> "in_progress";
                    case "Preview" -> "scheduled";
                    default -> "unknown";
                };
                for (String marker : List.of("postponed","cancel","suspended","delayed")) {
                    if (raw.toLowerCase(Locale.ROOT).contains(marker))
                        state = marker.equals("cancel") ? "canceled" : marker;
                }
                var home = row.at("/teams/home");
                var away = row.at("/teams/away");
                var game = game("MLB", row.required("gamePk"), row, home.at("/team/name").requireNonNull().asString(),
                        away.at("/team/name").requireNonNull().asString(),
                        status.path("startTimeTBD").asBoolean(false) ? null : row.get("gameDate"),
                        row.required("officialDate"), raw, state, venue);
                game.set("homeScore", home.get("score"));
                game.set("awayScore", away.get("score"));
                game.set("gameNumber", row.get("gameNumber"));
                game.put("venueBasis", "provider");
                output.add(new Fixture(game, venue));
            }
        }
        return output;
    }

    static JsonNode array(JsonNode rows) {
        if (!rows.isArray()) throw new IllegalArgumentException("Expected array");
        return rows;
    }

    private static ObjectNode game(String league, JsonNode id, JsonNode row, String home, String away,
                                   JsonNode when, JsonNode date, String raw, String state, JsonNode venue) {
        if (home.isBlank() || away.isBlank() || home.equals(away) || id.asLong(0) <= 0)
            throw new IllegalArgumentException("Invalid game");
        Instant start = when == null || when.isNull() ? null : Instant.parse(when.asString());
        String zone = venue == null ? null : venue.path("zone").asString(null);
        var local = start == null || zone == null ? null : start.atZone(ZoneId.of(zone));
        return JSON.createObjectNode().put("id", league.toLowerCase(Locale.ROOT) + "-" + id.asString())
                .put("league",league).put("season",row.required("season").asString())
                .put("home",home).put("away",away)
                .put("startUtc", start == null ? null : start.toString())
                .put("startLocal", local == null ? null : local.format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME))
                .put("date", (local == null ? LocalDate.parse(date.asString()) : local.toLocalDate()).toString())
                .put("status",state).put("providerStatus",raw)
                .put("venueId",venue == null ? null : venue.required("id").asString())
                .put("source",league.equals("NBA") ? NBA : MLB);
    }
}

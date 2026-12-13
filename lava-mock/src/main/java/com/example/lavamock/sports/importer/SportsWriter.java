/* Public sports cache only. SIMULATED / MOCK DATA has separate stores. */
package com.example.lavamock.sports.importer;

import java.nio.file.*;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;
import tools.jackson.databind.JsonNode;
import static com.example.lavamock.sports.importer.SportsImport.JSON;

/** All writes for a single task, including its run record, commit together. */
final class SportsWriter implements AutoCloseable {
    private final Connection db;

    SportsWriter(Path file, List<JsonNode> arenas) throws Exception {
        Files.createDirectories(file.toAbsolutePath().getParent());
        db = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath().toUri());
        try (var schema = getClass().getResourceAsStream("/sports.sql"); var stmt = db.createStatement()) {
            stmt.execute("PRAGMA foreign_keys=ON");
            db.setAutoCommit(false);
            for (String sql : new String(schema.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split(";"))
                if (!sql.isBlank()) stmt.execute(sql);
            for (var arena : arenas) venue(arena);
            db.commit();
        } catch (Exception e) {
            db.close();
            throw e;
        }
    }

    private void update(String sql, Object... values) throws SQLException {
        try (var stmt = db.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) stmt.setObject(i+1, values[i]);
            stmt.executeUpdate();
        }
    }

    private void venue(JsonNode v) throws SQLException {
        update("INSERT INTO venues VALUES (?,?) ON CONFLICT(id) DO UPDATE SET body=excluded.body",
                v.get("id").asString(), v.toString());
    }

    int games(List<Schedules.Fixture> fixtures, long now) throws SQLException {
        for (var f : fixtures) {
            if (f.venue() != null) venue(f.venue());
            var g = f.game();
            String id = g.get("id").asString();
            try (var stmt = db.prepareStatement("SELECT body FROM games WHERE id=?")) {
                stmt.setString(1,id);
                try (var rows = stmt.executeQuery()) {
                    if (rows.next()) {
                        var old = JSON.readTree(rows.getString(1));
                        if (List.of("home","away","venueId","startUtc","neutralSite","status").stream()
                                .anyMatch(k -> !old.path(k).equals(g.path(k))))
                            update("DELETE FROM tickets WHERE game_id=?", id);
                    }
                }
            }
            update("""
                    INSERT INTO games VALUES (?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET
                    day=excluded.day,venue_id=excluded.venue_id,body=excluded.body,observed=excluded.observed
                    """, id, g.get("league").asString(), g.get("date").asString(),
                    g.path("venueId").asString(null), g.toString(), now);
        }
        return fixtures.size();
    }

    JsonNode lookup(String venueId) throws SQLException {
        try (var stmt = db.prepareStatement("SELECT body FROM venues WHERE id=?")) {
            stmt.setString(1, venueId);
            try (var rows = stmt.executeQuery()) {
                if (!rows.next()) throw new IllegalArgumentException("Unknown venue");
                return JSON.readTree(rows.getString(1));
            }
        }
    }

    int enrich(String venueId, String kind, JsonNode body, long now) throws SQLException {
        update("INSERT OR REPLACE INTO enrichment VALUES (?,?,?,?)",venueId,kind,body.toString(),now);
        return body.get("items").size();
    }

    int tickets(String league, LocalDate start, LocalDate end, Map<String,String> links, long now) throws SQLException {
        int count = 0;
        try (var stmt = db.prepareStatement("SELECT id,body FROM games WHERE league=? AND day BETWEEN ? AND ?")) {
            stmt.setString(1, league);
            stmt.setString(2, start.toString());
            stmt.setString(3, end.toString());
            try (var rows = stmt.executeQuery()) {
                if (!rows.next()) throw new IllegalArgumentException("Import schedules first");
                do {
                    String id = rows.getString(1);
                    var game = JSON.readTree(rows.getString(2));
                    update("DELETE FROM tickets WHERE game_id=?",id);
                    var link = VenuePages.link(game, links);
                    if (link.isEmpty()) continue;
                    String home = game.get("home").asString();
                    var ticket = Map.of("id","official-"+id, "team",home, "name",home+" tickets",
                            "url",link.get(), "scope","team", "saleStatus","unknown",
                            "priceRanges",List.of(), "source",VenuePages.DIRECTORIES.get(league));
                    update("INSERT INTO tickets VALUES (?,?,?,?)","official-"+id,id,JSON.writeValueAsString(ticket),now);
                    count++;
                } while (rows.next());
            }
        }
        return count;
    }

    void finish(String task, int count, long now) throws SQLException {
        if (count < 0) db.rollback();
        else update("DELETE FROM tickets WHERE observed<=?",now-86400);
        update("INSERT INTO runs VALUES (?,?,?,?)",now,task,Math.max(count,0),count < 0 ? "failed" : "ok");
        db.commit();
    }

    @Override public void close() throws SQLException {
        db.close();
    }
}

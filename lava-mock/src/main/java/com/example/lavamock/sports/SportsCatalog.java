/* Public sports catalog. No SIMULATED / MOCK DATA is written here. */
package com.example.lavamock.sports;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.time.*;
import java.util.*;

public final class SportsCatalog {
    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};
    private final JsonMapper json = JsonMapper.builder().build();
    private final Path file;

    public SportsCatalog(Path file) {
        this.file = file;
    }

    public static class Unavailable extends IllegalStateException {
        public Unavailable() {
            super("Sports cache unavailable. Run the LAVA collect command.");
        }
    }

    private interface Query<T> {
        T run(Connection connection) throws SQLException;
    }

    private <T> T read(Query<T> query) {
        if (!Files.isRegularFile(file)) throw new Unavailable();
        try (Connection db = DriverManager.getConnection("jdbc:sqlite:" + file.toUri() + "?mode=ro")) {
            db.setAutoCommit(false);
            return query.run(db);
        } catch (SQLException e) {
            throw new Unavailable();
        }
    }

    private Map<String,Object> timed(ResultSet row, long ttl) throws SQLException {
        var result = json.readValue(row.getString("body"), OBJECT);
        Instant at = Instant.ofEpochSecond(row.getLong("observed"));
        result.put("retrievedAt", at.toString());
        result.put("stale", at.plusSeconds(ttl).isBefore(Instant.now()));
        return result;
    }

    public List<Map<String,Object>> games(LocalDate from, LocalDate to, String league, String team) {
        if (from.isAfter(to) || to.isAfter(from.plusDays(60))) {
            throw new IllegalArgumentException("Choose 1 to 61 days.");
        }
        return read(db -> {
            var games = new ArrayList<Map<String,Object>>();
            try (var stmt = db.prepareStatement("""
                    SELECT games.*, venues.body AS site,
                           (SELECT json_extract(t.body, '$.url') FROM tickets t WHERE t.game_id=games.id
                            AND t.observed > unixepoch()-86400 AND json_extract(t.body,'$.scope')='team'
                            LIMIT 1) AS ticket_url
                    FROM games LEFT JOIN venues ON venues.id=games.venue_id WHERE day BETWEEN ? AND ?
                    AND (? IS NULL OR league=? COLLATE NOCASE)
                    AND (? IS NULL OR json_extract(games.body,'$.home')=? COLLATE NOCASE
                                   OR json_extract(games.body,'$.away')=? COLLATE NOCASE)
                    ORDER BY day,json_extract(games.body,'$.startUtc'),games.id
                    """)) {
                stmt.setString(1, from.toString());
                stmt.setString(2, to.toString());
                stmt.setString(3, league);
                stmt.setString(4, league);
                for (int i = 5; i <= 7; i++) stmt.setString(i, team);
                try (var rows = stmt.executeQuery()) {
                    while (rows.next()) {
                        var game = gameRow(rows);
                        if (rows.getString("site") != null) {
                            var site = json.readValue(rows.getString("site"), OBJECT);
                            game.put("venueName", site.get("venue"));
                            game.put("city", Objects.toString(site.get("city"), ""));
                            if (site.get("state") != null) game.put("state", site.get("state"));
                            if (site.get("address") != null) game.put("venueAddress", site.get("address"));
                        }
                        if (rows.getString("ticket_url") != null)
                            game.put("teamTicketUrl", rows.getString("ticket_url"));
                        games.add(game);
                    }
                }
            }
            for (var game : games) {
                game.put("ticketPrice", ticketPrice(db, game));
                // SIMULATED: fictional restaurants a short walk from the venue.
                if (game.get("venueName") instanceof String name)
                    game.put("nearbyDining", NearbyDining.forVenue((String) game.get("venueId"), name));
            }
            return games;
        });
    }

    private Map<String,Object> gameRow(ResultSet row) throws SQLException {
        var game = timed(row, 86400);
        if ("in_progress".equals(game.get("status"))) {
            game.put("stale", row.getLong("observed") + 120 < Instant.now().getEpochSecond());
        }
        game.putIfAbsent("sample", false); // SIMULATED demo games carry sample=true
        return game;
    }

    /**
     * The labeled SIMULATED LAVA ticket price for a game: the stored row (scraped or simulated) when
     * the catalog has one, otherwise computed the same deterministic way. Never a Bilt price.
     */
    private Map<String,Object> ticketPrice(Connection db, Map<String,Object> game) {
        String id = String.valueOf(game.get("id"));
        try (var stmt = db.prepareStatement(
                "SELECT price_cents, price_source, source_url FROM prices WHERE id=?")) {
            stmt.setString(1, "ticket:" + id);
            try (var rows = stmt.executeQuery()) {
                if (rows.next()) return LavaPrices.label(rows.getLong(1), rows.getString(2), rows.getString(3));
            }
        } catch (SQLException olderCatalog) {
            // A catalog imported before prices existed: compute below.
        }
        LocalDate day = null;
        try {
            day = LocalDate.parse(String.valueOf(game.get("date")));
        } catch (RuntimeException noDate) {
            // Weekday and lead-time factors are skipped.
        }
        return LavaPrices.label(LavaPrices.ticketCents(id, (String) game.get("league"), (String) game.get("venueId"),
                day, LocalDate.now(ZoneOffset.UTC)), "simulated", null);
    }

    /** Labeled SIMULATED prices for a venue's concessions and lounge pass; empty when none are stored. */
    private List<Map<String,Object>> venuePrices(Connection db, String venueId) {
        var out = new ArrayList<Map<String,Object>>();
        try (var stmt = db.prepareStatement(
                "SELECT kind, label, price_cents, price_source, source_url FROM prices WHERE ref_id=? AND kind<>'ticket' ORDER BY kind,label")) {
            stmt.setString(1, venueId);
            try (var rows = stmt.executeQuery()) {
                while (rows.next()) {
                    var item = new LinkedHashMap<String,Object>();
                    item.put("kind", rows.getString(1));
                    item.put("name", rows.getString(2));
                    item.putAll(LavaPrices.label(rows.getLong(3), rows.getString(4), rows.getString(5)));
                    out.add(item);
                }
            }
        } catch (SQLException olderCatalog) {
            // No prices table yet.
        }
        return out;
    }

    public Map<String,Object> venue(String id) {
        return read(db -> venue(db, id));
    }

    private Map<String,Object> venue(Connection db, String id) throws SQLException {
        Map<String,Object> venue;
        try (var stmt = db.prepareStatement("SELECT body FROM venues WHERE id=?")) {
            stmt.setString(1, id);
            try (var rows = stmt.executeQuery()) {
                if (!rows.next()) throw new NoSuchElementException("Unknown venue");
                venue = json.readValue(rows.getString(1), OBJECT);
            }
        }
        try (var stmt = db.prepareStatement("SELECT * FROM enrichment WHERE venue_id=?")) {
            stmt.setString(1, id);
            try (var rows = stmt.executeQuery()) {
                while (rows.next()) venue.put(rows.getString("kind"), timed(rows, 604800));
            }
        }
        venue.put("prices", venuePrices(db, id));
        return venue;
    }

    public Map<String,Object> detail(String id) {
        return read(db -> {
            Map<String,Object> game;
            try (var stmt = db.prepareStatement("SELECT * FROM games WHERE id=?")) {
                stmt.setString(1, id);
                try (var rows = stmt.executeQuery()) {
                    if (!rows.next()) throw new NoSuchElementException("Unknown game");
                    game = gameRow(rows);
                }
            }
            if (game.get("venueId") instanceof String vid) game.put("venue", venue(db, vid));
            var tickets = new ArrayList<Map<String,Object>>();
            try (var stmt = db.prepareStatement("SELECT * FROM tickets WHERE game_id=? AND observed > ?")) {
                stmt.setString(1, id);
                stmt.setLong(2, Instant.now().getEpochSecond() - 86400);
                try (var rows = stmt.executeQuery()) {
                    while (rows.next()) {
                        var t = timed(rows, 3600);
                        if (Boolean.TRUE.equals(t.get("stale"))) t.remove("priceRanges");
                        tickets.add(t);
                    }
                }
            }
            game.put("tickets", tickets);
            game.put("ticketPrice", ticketPrice(db, game));
            return game;
        });
    }
}

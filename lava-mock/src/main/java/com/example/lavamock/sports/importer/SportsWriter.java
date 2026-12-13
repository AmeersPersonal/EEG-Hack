/* Public sports cache only. SIMULATED / MOCK DATA has separate stores. */
package com.example.lavamock.sports.importer;

import java.nio.file.*;
import java.sql.*;
import com.example.lavamock.sports.LavaPrices;
import java.time.LocalDate;
import java.time.ZoneOffset;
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
            ticketPrice(g, now);
        }
        return fixtures.size();
    }

    /** SIMULATED ticket price per game; a scraped price for the same game is kept. */
    private void ticketPrice(JsonNode g, long now) throws SQLException {
        String id = g.get("id").asString();
        LocalDate day = LocalDate.parse(g.get("date").asString());
        long cents = LavaPrices.ticketCents(id, g.path("league").asString(""), g.path("venueId").asString(null),
                day, LocalDate.now(ZoneOffset.UTC));
        update("""
                INSERT INTO prices VALUES (?,?,?,?,?,'simulated',NULL,1,?) ON CONFLICT(id) DO UPDATE SET
                price_cents=excluded.price_cents,observed=excluded.observed WHERE prices.price_source='simulated'
                """, "ticket:"+id, "ticket", id, g.path("home").asString("")+" tickets", cents, now);
    }

    /** A price for a venue item (concession, lounge pass). Always SIMULATED. */
    void itemPrice(String venueId, String kind, String name, long now) throws SQLException {
        String id = kind+":"+venueId+":"+name;
        update("INSERT OR REPLACE INTO prices VALUES (?,?,?,?,?,'simulated',NULL,1,?)",
                id, kind, venueId, name, LavaPrices.itemCents(id, name), now);
    }

    /**
     * Writes the SIMULATED demo games from demo-games.json (8 per league: NBA, MLB, NFL, NHL, MLS, each in
     * 8 states). Dates are offsets from today, so they never go stale. Without force, it only runs
     * when no real scheduled game falls in [today, end]. Old demo-* games, their tickets and prices
     * are replaced. Returns how many games were written (0 when skipped).
     */
    int demoGames(LocalDate today, LocalDate end, long now, boolean force) throws Exception {
        if (!force) {
            try (var stmt = db.prepareStatement("""
                    SELECT COUNT(*) FROM games WHERE day BETWEEN ? AND ?
                    AND json_extract(body,'$.status')='scheduled' AND id NOT LIKE 'demo-%'""")) {
                stmt.setString(1, today.toString());
                stmt.setString(2, end.toString());
                try (var rows = stmt.executeQuery()) {
                    if (rows.next() && rows.getInt(1) > 0) return 0;
                }
            }
        }
        JsonNode seed;
        try (var in = getClass().getResourceAsStream("/demo-games.json")) {
            seed = JSON.readTree(in);
        }
        for (var v : seed.get("venues")) venue(v);
        update("DELETE FROM tickets WHERE game_id LIKE 'demo-%'");
        update("DELETE FROM prices WHERE kind='ticket' AND ref_id LIKE 'demo-%'");
        update("DELETE FROM games WHERE id LIKE 'demo-%'");
        int count = 0;
        for (var g : seed.get("games")) {
            LocalDate day;
            if (g.hasNonNull("weekday")) {
                var weekday = java.time.DayOfWeek.valueOf(g.get("weekday").asString());
                day = today.plusDays(2).with(java.time.temporal.TemporalAdjusters.nextOrSame(weekday))
                        .plusWeeks(g.path("week").asInt(1) - 1L);
            } else {
                day = today.plusDays(g.get("dayOffset").asInt());
            }
            if (day.isAfter(end)) continue;
            String venueId = g.get("venueId").asString();
            JsonNode site;
            try {
                site = lookup(venueId);
            } catch (IllegalArgumentException unknownVenue) {
                continue; // a seed game whose venue is not in this catalog
            }
            var zone = java.time.ZoneId.of(site.path("zone").asString("America/New_York"));
            var local = day.atTime(java.time.LocalTime.parse(g.get("localTime").asString())).atZone(zone);
            String id = g.get("id").asString();
            var game = JSON.createObjectNode().put("id", id).put("league", g.get("league").asString())
                    .put("season", String.valueOf(day.getYear()))
                    .put("home", g.get("home").asString()).put("away", g.get("away").asString())
                    .put("startUtc", local.toInstant().toString())
                    .put("startLocal", local.toOffsetDateTime().toString())
                    .put("date", day.toString()).put("status", "scheduled")
                    .put("providerStatus", "SIMULATED demo game").put("venueId", venueId)
                    .put("neutralSite", false).put("venueBasis", "demo")
                    .put("source", "SIMULATED: LAVA demo seed (demo-games.json)")
                    .put("sample", true).put("simulated", true);
            update("""
                    INSERT INTO games VALUES (?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET
                    day=excluded.day,venue_id=excluded.venue_id,body=excluded.body,observed=excluded.observed
                    """, id, game.get("league").asString(), day.toString(), venueId, game.toString(), now);
            ticketPrice(game, now);
            count++;
        }
        return count;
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
        if (kind.equals("guide")) {
            for (var item : body.get("items"))
                if ("concession".equals(item.path("kind").asString("")) && item.hasNonNull("name"))
                    itemPrice(venueId, "concession", item.get("name").asString(), now);
            var site = lookup(venueId);
            itemPrice(venueId, "lounge_pass", site.path("venue").asString(venueId)+" lounge pass", now);
        }
        return body.get("items").size();
    }

    int tickets(String league, LocalDate start, LocalDate end, Map<String,String> links, long now) throws SQLException {
        return tickets(league, start, end, links, Map.of(), now);
    }

    /** scraped: team name to a "from $X" price in cents seen on the directory page (best effort). */
    int tickets(String league, LocalDate start, LocalDate end, Map<String,String> links,
                Map<String,Long> scraped, long now) throws SQLException {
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
                    Long from = scraped.entrySet().stream().filter(e -> home.equals(e.getKey())
                            || home.endsWith(" "+e.getKey())).map(Map.Entry::getValue).findFirst().orElse(null);
                    if (from != null) update("INSERT OR REPLACE INTO prices VALUES (?,?,?,?,?,'scraped',?,1,?)",
                            "ticket:"+id, "ticket", id, home+" tickets (from)", from,
                            VenuePages.DIRECTORIES.get(league), now);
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

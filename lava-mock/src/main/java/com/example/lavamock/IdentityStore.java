/*
 * SIMULATED / MOCK DATA: fictional people, example.com emails, no real credentials.
 * Mock LAVA MCP server for the Bilt x LAVA hackathon prototype.
 */
package com.example.lavamock;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * SQL side (SQLite): Bilt members, LAVA fan identities, consent links, dining partners, and the
 * made-up team-points tables (currencies and tiers).
 *
 * <p>Opens a fresh connection per call. SQLite enforces foreign keys per connection, so every
 * connection runs {@code PRAGMA foreign_keys = ON}.
 */
public class IdentityStore {

    private final Path database;

    public IdentityStore(Path database, Path sqlScript) {
        this.database = database;
        if (!Files.exists(database)) {
            try {
                Path parent = database.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            runScript(sqlScript);
        }
    }

    // ------------------------------------------------------------------ bootstrap

    /** Runs a .sql file: strips "--" comments, then executes each ';'-terminated statement. */
    public void runScript(Path sqlScript) {
        String sql;
        try {
            sql = Files.readString(sqlScript, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + sqlScript, e);
        }
        StringBuilder stripped = new StringBuilder();
        for (String line : sql.split("\\R")) {
            int comment = line.indexOf("--");
            stripped.append(comment >= 0 ? line.substring(0, comment) : line).append('\n');
        }
        try (Connection c = connect(); Statement st = c.createStatement()) {
            for (String statement : stripped.toString().split(";")) {
                if (!statement.isBlank()) {
                    st.execute(statement);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to run " + sqlScript + ": " + e.getMessage(), e);
        }
    }

    Connection connect() throws SQLException {
        Connection c = DriverManager.getConnection("jdbc:sqlite:" + database.toAbsolutePath());
        try (Statement st = c.createStatement()) {
            st.execute("PRAGMA foreign_keys = ON");
        }
        return c;
    }

    // ------------------------------------------------------------------ queries

    public Optional<Map<String, Object>> findMember(String biltMemberId) {
        return queryOne("SELECT * FROM bilt_members WHERE bilt_member_id = ?", biltMemberId);
    }

    public Optional<Map<String, Object>> findFan(String lavaFanId) {
        return queryOne("SELECT * FROM lava_fans WHERE lava_fan_id = ?", lavaFanId);
    }

    /** Link row joined with the fan's team/league/pass, looked up by Bilt member. */
    public Optional<Map<String, Object>> findLinkByMember(String biltMemberId) {
        return queryOne("""
                SELECT l.bilt_member_id, l.lava_fan_id, f.team, f.league, f.pass_id,
                       l.consent_scope, l.consented_at
                FROM identity_links l JOIN lava_fans f ON f.lava_fan_id = l.lava_fan_id
                WHERE l.bilt_member_id = ?""", biltMemberId);
    }

    /** Link row joined with the member's name/status/points, looked up by LAVA fan. */
    public Optional<Map<String, Object>> findLinkByFan(String lavaFanId) {
        return queryOne("""
                SELECT l.bilt_member_id, l.lava_fan_id, l.consent_scope, l.consented_at,
                       m.name, m.bilt_status, m.points_balance, m.city, m.state
                FROM identity_links l JOIN bilt_members m ON m.bilt_member_id = l.bilt_member_id
                WHERE l.lava_fan_id = ?""", lavaFanId);
    }

    public Optional<Map<String, Object>> findDiningPartnerByVenue(String venue) {
        return queryOne("SELECT * FROM dining_partners WHERE lower(venue) = lower(trim(?))", venue);
    }

    /** Inserts a consent link. Constraint violations surface as SQLException. */
    public void insertLink(String biltMemberId, String lavaFanId, String consentScope, String consentedAt)
            throws SQLException {
        try (Connection c = connect();
                PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO identity_links (bilt_member_id, lava_fan_id, consent_scope, consented_at) "
                                + "VALUES (?, ?, ?, ?)")) {
            ps.setString(1, biltMemberId);
            ps.setString(2, lavaFanId);
            ps.setString(3, consentScope);
            ps.setString(4, consentedAt);
            ps.executeUpdate();
        }
    }

    // ------------------------------------------------------------------ partner earnings (simulated)

    public Optional<Map<String, Object>> findDiningPartner(String partnerId) {
        return queryOne("SELECT * FROM dining_partners WHERE partner_id = ?", partnerId);
    }

    public Optional<Map<String, Object>> findPartnerEarning(String reference) {
        return queryOne("SELECT * FROM partner_earnings WHERE reference = ?", reference);
    }

    /** A fan's partner earnings, newest first. */
    public List<Map<String, Object>> partnerEarnings(String lavaFanId) {
        return query("SELECT * FROM partner_earnings WHERE lava_fan_id = ? ORDER BY created_at DESC, rowid DESC",
                lavaFanId);
    }

    /**
     * Records one earning in a single transaction: inserts the row and, for program BILT, credits the
     * member's points. {@code jsonWrite} runs inside the transaction, before the commit, so a failure on
     * either side leaves nothing behind. If the commit itself fails, {@code jsonUndo} restores the JSON.
     * A duplicate reference surfaces as SQLException (PRIMARY KEY).
     */
    public void insertPartnerEarning(Map<String, Object> row, Runnable jsonWrite, Runnable jsonUndo)
            throws SQLException {
        try (Connection c = connect()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("""
                        INSERT INTO partner_earnings (reference, lava_fan_id, bilt_member_id, partner_id, program,
                                                      amount_cents, points, status, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, 'earned', ?)""")) {
                    ps.setString(1, (String) row.get("reference"));
                    ps.setString(2, (String) row.get("lava_fan_id"));
                    ps.setString(3, (String) row.get("bilt_member_id"));
                    ps.setString(4, (String) row.get("partner_id"));
                    ps.setString(5, (String) row.get("program"));
                    ps.setLong(6, ((Number) row.get("amount_cents")).longValue());
                    ps.setLong(7, ((Number) row.get("points")).longValue());
                    ps.setString(8, (String) row.get("created_at"));
                    ps.executeUpdate();
                }
                if ("BILT".equals(row.get("program"))) {
                    creditMember(c, (String) row.get("bilt_member_id"), ((Number) row.get("points")).longValue());
                }
                jsonWrite.run();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
            commitOrUndo(c, jsonUndo);
        }
    }

    /**
     * Marks an earning reversed and takes its points back, in one transaction: for program BILT from
     * the member's balance (never below 0), for LAVA through {@code jsonWrite}. Returns false, changing
     * nothing, if the row is not currently 'earned'.
     */
    public boolean reversePartnerEarning(String reference, Runnable jsonWrite, Runnable jsonUndo) throws SQLException {
        try (Connection c = connect()) {
            c.setAutoCommit(false);
            try {
                Map<String, Object> row;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT program, bilt_member_id, points FROM partner_earnings "
                                + "WHERE reference = ? AND status = 'earned'")) {
                    ps.setString(1, reference);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            c.rollback();
                            return false;
                        }
                        row = Map.of("program", rs.getString(1), "member",
                                String.valueOf(rs.getString(2)), "points", rs.getLong(3));
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE partner_earnings SET status = 'reversed' WHERE reference = ?")) {
                    ps.setString(1, reference);
                    ps.executeUpdate();
                }
                if ("BILT".equals(row.get("program"))) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE bilt_members SET points_balance = MAX(points_balance - ?, 0) "
                                    + "WHERE bilt_member_id = ?")) {
                        ps.setLong(1, (Long) row.get("points"));
                        ps.setString(2, (String) row.get("member"));
                        ps.executeUpdate();
                    }
                } else {
                    jsonWrite.run();
                }
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
            commitOrUndo(c, jsonUndo);
            return true;
        }
    }

    private static void creditMember(Connection c, String biltMemberId, long points) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE bilt_members SET points_balance = points_balance + ? WHERE bilt_member_id = ?")) {
            ps.setLong(1, points);
            ps.setString(2, biltMemberId);
            if (ps.executeUpdate() != 1) {
                throw new SQLException("No Bilt member " + biltMemberId);
            }
        }
    }

    private static void commitOrUndo(Connection c, Runnable jsonUndo) throws SQLException {
        try {
            c.commit();
        } catch (SQLException e) {
            jsonUndo.run();
            throw e;
        }
    }

    // ------------------------------------------------------------------ team points (made-up rules)

    /** A team's currency and earn rules. */
    public Optional<Map<String, Object>> findTeamProgram(String team) {
        return queryOne("""
                SELECT team, currency_name, points_per_dollar, checkin_bonus, streak_bonus
                FROM team_currencies
                WHERE team = ?""", team);
    }

    /** The team's fan tiers, lowest first. */
    public List<Map<String, Object>> loyaltyTiers(String team) {
        return query("SELECT tier_name, min_lifetime_points FROM loyalty_tiers WHERE team = ? "
                + "ORDER BY min_lifetime_points", team);
    }

    /** Generic read helper (also used by tests for integrity checks). */
    public List<Map<String, Object>> query(String sql, Object... params) {
        try (Connection c = connect(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                List<Map<String, Object>> rows = new ArrayList<>();
                ResultSetMetaData md = rs.getMetaData();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int col = 1; col <= md.getColumnCount(); col++) {
                        row.put(md.getColumnLabel(col), rs.getObject(col));
                    }
                    rows.add(row);
                }
                return rows;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Query failed: " + e.getMessage(), e);
        }
    }

    private Optional<Map<String, Object>> queryOne(String sql, Object... params) {
        List<Map<String, Object>> rows = query(sql, params);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }
}

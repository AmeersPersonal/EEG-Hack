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
import java.util.function.LongConsumer;

/**
 * SQL side (SQLite): Bilt members, LAVA fan identities, consent links, dining partners, and the
 * made-up team-points tables (currencies, tiers, exchange rates, exchange transactions).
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

    // ------------------------------------------------------------------ team points (made-up rates)

    /** A team's currency, earn rules and exchange rate (team_currencies JOIN exchange_rates). */
    public Optional<Map<String, Object>> findTeamProgram(String team) {
        return queryOne("""
                SELECT c.team, c.currency_name, c.points_per_dollar, c.checkin_bonus, c.streak_bonus,
                       r.team_points_per_bilt_point, r.min_exchange, r.daily_exchange_cap, r.rent_day_bonus_pct
                FROM team_currencies c JOIN exchange_rates r ON r.team = c.team
                WHERE c.team = ?""", team);
    }

    /** The team's fan tiers, lowest first. */
    public List<Map<String, Object>> loyaltyTiers(String team) {
        return query("SELECT tier_name, min_lifetime_points FROM loyalty_tiers WHERE team = ? "
                + "ORDER BY min_lifetime_points", team);
    }

    /** Team points this fan already exchanged on the given UTC date (YYYY-MM-DD). */
    public long teamPointsExchangedOn(String lavaFanId, String utcDate) {
        Object n = query("SELECT COALESCE(SUM(team_points_spent), 0) AS n FROM exchange_transactions "
                + "WHERE lava_fan_id = ? AND substr(created_at, 1, 10) = ?", lavaFanId, utcDate).get(0).get("n");
        return ((Number) n).longValue();
    }

    /**
     * Records an exchange in one SQL transaction: inserts the {@code exchange_transactions} row,
     * credits {@code bilt_members.points_balance}, then runs {@code beforeCommit} with the new id
     * (the caller writes the JSON ledger there) and commits. If anything throws, including
     * {@code beforeCommit} or the commit itself, the SQL changes are rolled back and the exception
     * is rethrown. Undoing a JSON write that already happened is the caller's job.
     *
     * @return the new exchange id
     */
    public long recordExchange(String biltMemberId, String lavaFanId, long teamPointsSpent, long biltPointsReceived,
            String createdAt, LongConsumer beforeCommit) throws SQLException {
        try (Connection c = connect()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO exchange_transactions (bilt_member_id, lava_fan_id, team_points_spent, "
                                + "bilt_points_received, created_at) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, biltMemberId);
                    ps.setString(2, lavaFanId);
                    ps.setLong(3, teamPointsSpent);
                    ps.setLong(4, biltPointsReceived);
                    ps.setString(5, createdAt);
                    ps.executeUpdate();
                }
                long id;
                try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT last_insert_rowid()")) {
                    rs.next();
                    id = rs.getLong(1);
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE bilt_members SET points_balance = points_balance + ? WHERE bilt_member_id = ?")) {
                    ps.setLong(1, biltPointsReceived);
                    ps.setString(2, biltMemberId);
                    if (ps.executeUpdate() != 1) {
                        throw new SQLException("No Bilt member " + biltMemberId + " to credit");
                    }
                }
                beforeCommit.accept(id);
                commit(c);
                return id;
            } catch (SQLException | RuntimeException e) {
                try {
                    c.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            }
        }
    }

    /** Commit step, separate so tests can simulate a commit failure. */
    protected void commit(Connection c) throws SQLException {
        c.commit();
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

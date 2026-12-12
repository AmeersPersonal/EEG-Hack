/*
 * SIMULATED / MOCK DATA: fictional people, example.com emails, no real credentials.
 * Mock LAVA MCP server for the Bilt x LAVA hackathon prototype.
 * Team currencies, earn rules, tiers and exchange rates are MADE UP.
 */
package com.example.lavamock;

import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.example.lavamock.LoyaltyDocs.LedgerEntry;
import com.example.lavamock.LoyaltyDocs.Reward;
import com.example.lavamock.LoyaltyDocs.TeamPoints;

import tools.jackson.databind.json.JsonMapper;

/**
 * Team loyalty points: each team's own currency (JSON balance and ledger) and converting it into
 * Bilt Points (SQL rates and transactions).
 *
 * <p>All math is on {@code long} whole points, and division always rounds down. "Today" and
 * "rent day" come from the injected {@link Clock}, in UTC.
 */
public class TeamPointsService {

    /**
     * Consent scopes that allow exchanging points. The existing scopes are profile_only,
     * profile_and_checkins and full. Only {@code full} covers offers and checkout.
     */
    public static final Set<String> EXCHANGE_SCOPES = Set.of("full");
    static final int RECENT_LEDGER_ENTRIES = 5;
    static final String RATE_NOTICE = "MADE-UP exchange rate for a demo. Not a real LAVA, Bilt or team rate.";

    private static final Logger LOG = LoggerFactory.getLogger(TeamPointsService.class);

    private final IdentityStore identity;
    private final FanDocumentStore fans;
    private final JsonMapper mapper;
    private final Clock clock;

    public TeamPointsService(IdentityStore identity, FanDocumentStore fans, JsonMapper mapper, Clock clock) {
        this.identity = identity;
        this.fans = fans;
        this.mapper = mapper;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ get_team_points

    public Map<String, Object> getTeamPoints(String lavaFanId) {
        Loaded f = load(lavaFanId);
        if (f.error != null) {
            return f.error;
        }
        List<Map<String, Object>> tiers = identity.loyaltyTiers(f.team);
        long lifetime = orZero(f.points.lifetimeEarned());

        Map<String, Object> out = LavaService.ok();
        out.put("lava_fan_id", lavaFanId);
        out.put("team", f.team);
        out.put("currency", f.points.currency());
        out.put("balance", f.points.balance());
        out.put("lifetime_earned", lifetime);
        out.put("tier", f.points.tier());
        out.put("next_tier", nextTier(tiers, lifetime));
        if (f.points.streak() != null) {
            out.put("streak", LoyaltyDocs.toMap(mapper, f.points.streak()));
        }
        Map<String, Object> rules = new LinkedHashMap<>();
        rules.put("points_per_dollar", f.program.get("points_per_dollar"));
        rules.put("checkin_bonus", f.program.get("checkin_bonus"));
        rules.put("streak_bonus", f.program.get("streak_bonus"));
        rules.put("streak_rule", "streak_bonus is paid on each home check-in once the fan has 3+ home games in a row");
        rules.put("notice", "MADE-UP earn rules for a demo.");
        out.put("earn_rules", rules);

        List<LedgerEntry> ledger = new ArrayList<>(LoyaltyDocs.ledger(mapper, f.doc));
        Collections.reverse(ledger); // so that, after the stable sort, same-second entries list newest first
        ledger.sort(Comparator.comparing((LedgerEntry e) -> e.date() == null ? "" : e.date()).reversed());
        out.put("recent_ledger", ledger.stream().limit(RECENT_LEDGER_ENTRIES)
                .map(e -> LoyaltyDocs.toMap(mapper, e)).toList());
        out.put("ledger_entries_total", ledger.size());
        return out;
    }

    // ------------------------------------------------------------------ get_rewards_catalog

    public Map<String, Object> getRewardsCatalog(String lavaFanId) {
        Loaded f = load(lavaFanId);
        if (f.error != null) {
            return f.error;
        }
        long balance = f.points.balance();
        List<Reward> rewards = new ArrayList<>(LoyaltyDocs.rewards(mapper, f.doc));
        rewards.sort(Comparator.comparing(r -> orZero(r.pointsCost())));

        List<Map<String, Object>> affordable = new ArrayList<>();
        List<Map<String, Object>> needMore = new ArrayList<>();
        for (Reward r : rewards) {
            long cost = orZero(r.pointsCost());
            Map<String, Object> item = LoyaltyDocs.toMap(mapper, r);
            if (cost <= balance) {
                affordable.add(item);
            } else {
                item.put("points_short", cost - balance);
                needMore.add(item);
            }
        }
        Map<String, Object> out = LavaService.ok();
        out.put("lava_fan_id", lavaFanId);
        out.put("team", f.team);
        out.put("currency", f.points.currency());
        out.put("balance", balance);
        out.put("affordable_now", affordable);
        out.put("needs_more_points", needMore);
        out.put("closest_reward", needMore.isEmpty() ? null : needMore.get(0));
        return out;
    }

    // ------------------------------------------------------------------ preview_exchange

    /** Read-only: what an exchange would give today, plus anything that would block it. */
    public Map<String, Object> previewExchange(String lavaFanId, long teamPoints) {
        Loaded f = load(lavaFanId);
        if (f.error != null) {
            return f.error;
        }
        if (teamPoints <= 0) {
            return invalidAmount(teamPoints);
        }
        Quote q = quote(f, teamPoints);

        List<Map<String, Object>> blockers = new ArrayList<>();
        Optional<Map<String, Object>> link = identity.findLinkByFan(lavaFanId);
        if (link.isEmpty()) {
            blockers.add(blocker("not_linked", notLinkedMessage(lavaFanId)));
        } else if (!EXCHANGE_SCOPES.contains((String) link.get().get("consent_scope"))) {
            blockers.add(blocker("consent_scope_excludes_exchange", scopeMessage((String) link.get().get("consent_scope"))));
        }
        Map<String, Object> limits = limitProblem(f, q, lavaFanId);
        if (limits != null) {
            blockers.add(blocker((String) limits.get("reason"), (String) limits.get("message")));
        }

        Map<String, Object> out = LavaService.ok();
        out.put("lava_fan_id", lavaFanId);
        out.put("team", f.team);
        out.put("currency", f.points.currency());
        out.put("balance", f.points.balance());
        out.putAll(q.toMap());
        out.put("can_exchange", blockers.isEmpty());
        out.put("blockers", blockers);
        out.put("read_only", true);
        return out;
    }

    // ------------------------------------------------------------------ exchange_team_points

    /**
     * Checks consent, minimum, daily cap and balance. Then it records the exchange in SQL (row plus
     * Bilt Points credit) and deducts the team points in JSON (balance plus ledger entry) as one
     * unit. If either write fails, both are undone.
     */
    public Map<String, Object> exchangeTeamPoints(String biltMemberId, String lavaFanId, long teamPoints) {
        // Holding the store's monitor serializes this with every other JSON write in this process,
        // so the balance we check is still the balance when we deduct.
        synchronized (fans) {
            if (identity.findMember(biltMemberId).isEmpty()) {
                return LavaService.error("member_not_found", "No Bilt member " + biltMemberId);
            }
            Loaded f = load(lavaFanId);
            if (f.error != null) {
                return f.error;
            }
            Map<String, Object> consent = consentProblem(biltMemberId, lavaFanId);
            if (consent != null) {
                return consent;
            }
            if (teamPoints <= 0) {
                return invalidAmount(teamPoints);
            }
            Quote q = quote(f, teamPoints);
            Map<String, Object> limits = limitProblem(f, q, lavaFanId);
            if (limits != null) {
                return limits;
            }

            String createdAt = clock.instant().truncatedTo(ChronoUnit.SECONDS).toString();
            String currency = f.points.currency();
            Map<String, Object> preImage = f.doc; // a private, freshly parsed copy of the document
            AtomicBoolean jsonWritten = new AtomicBoolean(false);
            long exchangeId;
            try {
                exchangeId = identity.recordExchange(biltMemberId, lavaFanId, q.used, q.total, createdAt, id -> {
                    if (fans.update(lavaFanId, doc -> deduct(doc, q, id, biltMemberId, createdAt, currency)).isEmpty()) {
                        throw new IllegalStateException("Fan document " + lavaFanId + " disappeared");
                    }
                    jsonWritten.set(true);
                });
            } catch (SQLException | RuntimeException e) {
                boolean restored = !jsonWritten.get() || restore(lavaFanId, preImage);
                LOG.error("SIMULATED exchange {} -> {} failed, SQL rolled back, JSON restored={}: {}",
                        lavaFanId, biltMemberId, restored, e.toString());
                Map<String, Object> out = LavaService.error("exchange_failed", restored
                        ? "The exchange did not go through and nothing was changed: " + e.getMessage()
                        : "The exchange failed and the JSON ledger could not be restored. Reset the mock data: "
                                + e.getMessage());
                out.put("rolled_back", restored);
                return out;
            }

            Map<String, Object> out = LavaService.ok();
            out.put("exchange_id", exchangeId);
            out.put("bilt_member_id", biltMemberId);
            out.put("lava_fan_id", lavaFanId);
            out.put("team", f.team);
            out.put("currency", currency);
            out.put("team_points_spent", q.used);
            out.put("bilt_points_received", q.total);
            out.put("breakdown", q.toMap());
            out.put("team_points_balance", f.points.balance() - q.used);
            out.put("bilt_points_balance", identity.findMember(biltMemberId).orElseThrow().get("points_balance"));
            out.put("daily_cap_remaining", q.cap - identity.teamPointsExchangedOn(lavaFanId, q.date));
            out.put("created_at", createdAt);
            return out;
        }
    }

    // ------------------------------------------------------------------ rules

    /** Whole-point quote. bilt = floor(used / rate), bonus = floor(bilt * pct / 100) on the 1st. */
    record Quote(String date, long requested, long rate, long used, long leftOver, long base, boolean rentDay,
            long rentDayBonusPct, long bonus, long total, long min, long cap) {

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date_utc", date);
            m.put("team_points_requested", requested);
            m.put("team_points_per_bilt_point", rate);
            m.put("team_points_used", used);
            m.put("team_points_left_over", leftOver);
            m.put("base_bilt_points", base);
            m.put("rent_day", rentDay);
            m.put("rent_day_bonus_pct", rentDayBonusPct);
            m.put("rent_day_bonus_points", bonus);
            m.put("total_bilt_points", total);
            m.put("min_exchange", min);
            m.put("daily_exchange_cap", cap);
            m.put("rate_notice", RATE_NOTICE);
            return m;
        }
    }

    private Quote quote(Loaded f, long requested) {
        long rate = num(f.program, "team_points_per_bilt_point");
        long pct = num(f.program, "rent_day_bonus_pct");
        LocalDate today = today();
        boolean rentDay = today.getDayOfMonth() == 1;
        long base = requested / rate;
        long used = Math.multiplyExact(base, rate);
        long bonus = rentDay ? Math.multiplyExact(base, pct) / 100 : 0;
        return new Quote(today.toString(), requested, rate, used, requested - used, base, rentDay, pct, bonus,
                Math.addExact(base, bonus), num(f.program, "min_exchange"), num(f.program, "daily_exchange_cap"));
    }

    /** Minimum, then daily cap, then balance. Null when the amount is fine. */
    private Map<String, Object> limitProblem(Loaded f, Quote q, String lavaFanId) {
        if (q.used < q.min) {
            Map<String, Object> e = LavaService.error("below_minimum", "Minimum exchange is " + q.min + " "
                    + f.points.currency() + " (" + q.used + " usable from " + q.requested + " requested).");
            e.put("min_exchange", q.min);
            return e;
        }
        long already = identity.teamPointsExchangedOn(lavaFanId, q.date);
        if (already + q.used > q.cap) {
            Map<String, Object> e = LavaService.error("daily_cap_exceeded", "Daily cap is " + q.cap + " "
                    + f.points.currency() + ". Already exchanged today (UTC): " + already + ".");
            e.put("daily_exchange_cap", q.cap);
            e.put("exchanged_today", already);
            e.put("remaining_today", Math.max(0, q.cap - already));
            return e;
        }
        long balance = f.points.balance();
        if (q.used > balance) {
            Map<String, Object> e = LavaService.error("insufficient_balance", "Balance is " + balance + " "
                    + f.points.currency() + ", requested " + q.used + ".");
            e.put("balance", balance);
            return e;
        }
        return null;
    }

    /** Exchange needs this member linked to this fan with a scope covering offers and checkout. */
    private Map<String, Object> consentProblem(String biltMemberId, String lavaFanId) {
        Optional<Map<String, Object>> link = identity.findLinkByMember(biltMemberId);
        if (link.isEmpty()) {
            Map<String, Object> e = LavaService.error("not_linked", notLinkedMessage(lavaFanId));
            e.put("bilt_member_id", biltMemberId);
            e.put("hint", "Ask the member for consent, then call link_accounts with consent_scope full.");
            return e;
        }
        if (!lavaFanId.equals(link.get().get("lava_fan_id"))) {
            return LavaService.error("link_mismatch",
                    biltMemberId + " is linked to " + link.get().get("lava_fan_id") + ", not " + lavaFanId + ".");
        }
        String scope = (String) link.get().get("consent_scope");
        if (!EXCHANGE_SCOPES.contains(scope)) {
            Map<String, Object> e = LavaService.error("consent_scope_excludes_exchange", scopeMessage(scope));
            e.put("consent_scope", scope);
            return e;
        }
        return null;
    }

    /** Runs inside the JSON write: lowers the balance and appends the exchange ledger entry. */
    private void deduct(Map<String, Object> doc, Quote q, long exchangeId, String biltMemberId, String createdAt,
            String currency) {
        Map<String, Object> points = FanDocumentStore.asMap(doc.get("points"));
        long balance = points == null || !(points.get("balance") instanceof Number n) ? -1 : n.longValue();
        if (balance < q.used) {
            throw new IllegalStateException("Balance changed during the exchange (now " + balance + ")");
        }
        points.put("balance", balance - q.used);
        List<Object> ledger = FanDocumentStore.asList(doc.get("ledger"));
        if (ledger == null) {
            ledger = new ArrayList<>();
            doc.put("ledger", ledger);
        }
        String reason = "Exchanged " + q.used + " " + currency + " for " + q.total + " Bilt Points"
                + (q.bonus > 0 ? " (incl. " + q.bonus + " rent-day bonus)" : "");
        ledger.add(LoyaltyDocs.toMap(mapper, new LedgerEntry(createdAt, LedgerEntry.EXCHANGE, -q.used, reason,
                exchangeId, q.total, biltMemberId)));
    }

    private boolean restore(String lavaFanId, Map<String, Object> preImage) {
        try {
            fans.update(lavaFanId, doc -> {
                doc.clear();
                doc.putAll(preImage);
            });
            return true;
        } catch (RuntimeException e) {
            LOG.error("SIMULATED: could not restore fan document {}: {}", lavaFanId, e.toString());
            return false;
        }
    }

    // ------------------------------------------------------------------ helpers

    /** A fan document, its SQL team program and its points block. On failure, {@code error} is set. */
    private record Loaded(Map<String, Object> doc, String team, Map<String, Object> program, TeamPoints points,
            Map<String, Object> error) {
        static Loaded fail(Map<String, Object> error) {
            return new Loaded(null, null, null, null, error);
        }
    }

    private Loaded load(String lavaFanId) {
        Optional<Map<String, Object>> doc = fans.find(lavaFanId);
        Optional<Map<String, Object>> row = identity.findFan(lavaFanId);
        if (doc.isEmpty() || row.isEmpty()) {
            return Loaded.fail(LavaService.error("fan_not_found", "No LAVA fan " + lavaFanId));
        }
        String team = (String) row.get().get("team");
        Optional<Map<String, Object>> program = identity.findTeamProgram(team);
        if (program.isEmpty()) {
            return Loaded.fail(LavaService.error("no_team_currency", "No mock points currency for " + team));
        }
        TeamPoints points = LoyaltyDocs.points(mapper, doc.get());
        if (points == null || points.balance() == null) {
            return Loaded.fail(LavaService.error("points_not_set_up", lavaFanId + " has no points balance yet"));
        }
        return new Loaded(doc.get(), team, program.get(), points, null);
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static Map<String, Object> nextTier(List<Map<String, Object>> tiers, long lifetime) {
        for (Map<String, Object> t : tiers) {
            long min = num(t, "min_lifetime_points");
            if (min > lifetime) {
                Map<String, Object> next = new LinkedHashMap<>();
                next.put("tier", t.get("tier_name"));
                next.put("min_lifetime_points", min);
                next.put("points_to_go", min - lifetime);
                return next;
            }
        }
        return null; // already at the top tier
    }

    private static Map<String, Object> invalidAmount(long teamPoints) {
        return LavaService.error("invalid_amount", "team_points must be a whole number above 0, got " + teamPoints);
    }

    private static String notLinkedMessage(String lavaFanId) {
        return lavaFanId + " is not linked to a Bilt account, so its points cannot be exchanged yet.";
    }

    private static String scopeMessage(String scope) {
        return "Consent scope '" + scope + "' does not cover offers and checkout. Exchanging needs scope "
                + EXCHANGE_SCOPES + ".";
    }

    private static Map<String, Object> blocker(String reason, String message) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("reason", reason);
        b.put("message", message);
        return b;
    }

    private static long num(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    private static long orZero(Long value) {
        return value == null ? 0 : value;
    }
}

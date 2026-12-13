/*
 * SIMULATED / MOCK DATA: fictional people, example.com emails, no real credentials.
 * Mock LAVA MCP server for the Bilt x LAVA hackathon prototype.
 * Team currencies, earn rules and tiers are MADE UP.
 */
package com.example.lavamock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.example.lavamock.LoyaltyDocs.LedgerEntry;
import com.example.lavamock.LoyaltyDocs.Reward;
import com.example.lavamock.LoyaltyDocs.TeamPoints;

import tools.jackson.databind.json.JsonMapper;

/**
 * Team loyalty points: each team's own currency (JSON balance and ledger). Team points are spent
 * only on that team's rewards. They are never converted into Bilt Points.
 */
public class TeamPointsService {

    static final int RECENT_LEDGER_ENTRIES = 5;

    private final IdentityStore identity;
    private final FanDocumentStore fans;
    private final JsonMapper mapper;

    public TeamPointsService(IdentityStore identity, FanDocumentStore fans, JsonMapper mapper) {
        this.identity = identity;
        this.fans = fans;
        this.mapper = mapper;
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

    private static long num(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    private static long orZero(Long value) {
        return value == null ? 0 : value;
    }
}

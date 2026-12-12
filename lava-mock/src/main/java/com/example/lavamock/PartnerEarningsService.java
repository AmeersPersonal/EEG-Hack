/*
 * SIMULATED / MOCK DATA: fictional people, example.com emails, no real credentials.
 * Mock LAVA MCP server for the Bilt x LAVA hackathon prototype.
 * Earn rates and dining partner multipliers are MADE UP.
 */
package com.example.lavamock;

import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * ============================================================================
 * @file: PartnerEarningsService
 * @module: lava-mock
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Points for paying at a dining partner. The fan picks ONE program per purchase:
 *   BILT credits bilt_members.points_balance (SQL), LAVA credits the fan's team points (JSON
 *   balance, lifetime, tier and an "earn" ledger entry). The partner's points_multiplier scales the
 *   program's own base rate. Nothing is ever converted between programs. Each purchase reference
 *   earns at most once; a reversal takes the points back once (never below 0). All math is whole
 *   numbers: multipliers are read in tenths and results are floored.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Dinner near the arena earns extra points in the program the fan chose: Bilt Points, or their
 *   team's own points. A refund takes them back.
 * ============================================================================
 */
public class PartnerEarningsService {

    /** MADE-UP base Bilt earn rate at dining partners, before the partner's multiplier. */
    public static final long BILT_POINTS_PER_DOLLAR = 1;
    public static final Set<String> PROGRAMS = Set.of("BILT", "LAVA");
    static final long MAX_AMOUNT_CENTS = 10_000_000;
    static final int MAX_REFERENCE_LENGTH = 100;
    private static final Set<String> SCOPES_ALLOWING_BILT = Set.of("profile_and_checkins", "full");

    private final IdentityStore identity;
    private final FanDocumentStore fans;

    public PartnerEarningsService(IdentityStore identity, FanDocumentStore fans) {
        this.identity = identity;
        this.fans = fans;
    }

    /**
     * ============================================================================
     * @function: check
     * @module: lava-mock
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Read-only. Validates fan, partner, program and (for BILT) consent, and returns the effective
     *   rate. Errors: fan_not_found, partner_not_found, invalid_program, points_not_set_up,
     *   not_linked, consent_scope_excludes_checkins.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   "Can I earn here, and how fast?" before paying.
     * ============================================================================
     */
    public Map<String, Object> check(String lavaFanId, String partnerId, String program) {
        Plan plan = plan(lavaFanId, partnerId, program);
        if (plan.error != null) {
            return plan.error;
        }
        Map<String, Object> out = LavaService.ok();
        describe(out, plan);
        out.put("points_per_dollar", plan.perDollarTenths / 10.0);
        out.put("read_only", true);
        return out;
    }

    /**
     * ============================================================================
     * @function: earn
     * @module: lava-mock
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Credits floor(amountCents x base rate x multiplier / 100) points to the chosen program,
     *   atomically across SQL and JSON. A reference seen before returns the stored row with
     *   duplicate=true and changes nothing. Errors: those of check, plus invalid_amount,
     *   invalid_reference, earn_failed.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Pays out the points for one dinner, exactly once.
     * ============================================================================
     */
    public Map<String, Object> earn(String reference, String lavaFanId, String partnerId, String program,
                                    long amountCents) {
        if (reference == null || reference.isBlank() || reference.length() > MAX_REFERENCE_LENGTH) {
            return LavaService.error("invalid_reference",
                    "reference must be 1 to " + MAX_REFERENCE_LENGTH + " characters");
        }
        if (amountCents < 1 || amountCents > MAX_AMOUNT_CENTS) {
            return LavaService.error("invalid_amount", "amount_cents must be from 1 to " + MAX_AMOUNT_CENTS);
        }
        Optional<Map<String, Object>> existing = identity.findPartnerEarning(reference);
        if (existing.isPresent()) {
            return duplicate(existing.get());
        }
        Plan plan = plan(lavaFanId, partnerId, program);
        if (plan.error != null) {
            return plan.error;
        }
        long points = amountCents * plan.perDollarTenths / 1000;
        String now = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("reference", reference);
        row.put("lava_fan_id", lavaFanId);
        row.put("bilt_member_id", plan.biltMemberId);
        row.put("partner_id", partnerId);
        row.put("program", program);
        row.put("amount_cents", amountCents);
        row.put("points", points);
        row.put("created_at", now);

        Map<String, Object> before = new LinkedHashMap<>();
        Map<String, Object> after = new LinkedHashMap<>();
        Runnable jsonWrite = () -> {
            if ("LAVA".equals(program) && points > 0) {
                String reason = "Dining at " + plan.partner.get("name") + ": $" + dollars(amountCents)
                        + " x " + plan.teamPerDollar + " x " + plan.multiplier + " partner multiplier";
                after.putAll(changeTeamPoints(lavaFanId, plan.team, points, "earn", reason, reference, partnerId,
                        before));
            }
        };
        try {
            identity.insertPartnerEarning(row, jsonWrite, () -> restore(lavaFanId, before));
        } catch (SQLException e) {
            Optional<Map<String, Object>> raced = identity.findPartnerEarning(reference);
            if (raced.isPresent()) {
                return duplicate(raced.get());
            }
            return LavaService.error("earn_failed", "Could not record the earning: " + e.getMessage());
        }

        Map<String, Object> out = LavaService.ok();
        out.put("reference", reference);
        describe(out, plan);
        out.put("amount_cents", amountCents);
        out.put("points_earned", points);
        if ("BILT".equals(program)) {
            out.put("bilt_points_balance",
                    identity.findMember(plan.biltMemberId).map(m -> m.get("points_balance")).orElse(null));
        } else {
            out.put("team_points_balance", after.getOrDefault("balance", plan.teamBalance));
            out.put("tier", after.getOrDefault("tier", plan.teamTier));
            out.put("tier_changed", after.containsKey("tier") && !after.get("tier").equals(plan.teamTier));
        }
        out.put("duplicate", false);
        out.put("created_at", now);
        return out;
    }

    /**
     * ============================================================================
     * @function: reverse
     * @module: lava-mock
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Takes back an earning once: BILT from the member's balance, LAVA with a "reversal" ledger
     *   entry. Balances never go below 0; lifetime and tier drop with it. Repeats return
     *   already_reversed=true. Errors: earning_not_found, reverse_failed.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A refunded dinner gives back the points it earned.
     * ============================================================================
     */
    public Map<String, Object> reverse(String reference) {
        Optional<Map<String, Object>> found = identity.findPartnerEarning(reference);
        if (found.isEmpty()) {
            return LavaService.error("earning_not_found", "No partner earning " + reference);
        }
        Map<String, Object> row = found.get();
        String fanId = (String) row.get("lava_fan_id");
        long points = ((Number) row.get("points")).longValue();
        Map<String, Object> before = new LinkedHashMap<>();
        Runnable jsonWrite = () -> {
            if (points > 0) {
                String team = identity.findFan(fanId).map(f -> (String) f.get("team")).orElse(null);
                changeTeamPoints(fanId, team, -points, "reversal", "Refund: dining purchase reversed", reference,
                        (String) row.get("partner_id"), before);
            }
        };
        boolean reversed;
        try {
            reversed = identity.reversePartnerEarning(reference, jsonWrite, () -> restore(fanId, before));
        } catch (SQLException e) {
            return LavaService.error("reverse_failed", "Could not reverse the earning: " + e.getMessage());
        }
        Map<String, Object> out = LavaService.ok();
        out.put("reference", reference);
        out.put("program", row.get("program"));
        out.put("points_reversed", reversed ? points : 0);
        out.put("already_reversed", !reversed);
        return out;
    }

    /**
     * ============================================================================
     * @function: list
     * @module: lava-mock
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Read-only. A fan's partner earnings, newest first. Error: fan_not_found.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   "What have my dinners earned me?"
     * ============================================================================
     */
    public Map<String, Object> list(String lavaFanId) {
        if (identity.findFan(lavaFanId).isEmpty()) {
            return LavaService.error("fan_not_found", "No LAVA fan " + lavaFanId);
        }
        List<Map<String, Object>> rows = identity.partnerEarnings(lavaFanId);
        long bilt = 0;
        long lava = 0;
        for (Map<String, Object> r : rows) {
            if ("earned".equals(r.get("status"))) {
                long p = ((Number) r.get("points")).longValue();
                if ("BILT".equals(r.get("program"))) {
                    bilt += p;
                } else {
                    lava += p;
                }
            }
        }
        Map<String, Object> out = LavaService.ok();
        out.put("lava_fan_id", lavaFanId);
        out.put("earnings", rows);
        out.put("total_bilt_points_earned", bilt);
        out.put("total_team_points_earned", lava);
        out.put("rate_notice", "MADE-UP earn rates for a demo. Programs stay separate.");
        return out;
    }

    // ------------------------------------------------------------------ helpers

    /** What an earn would use. On failure, {@code error} is set. */
    private record Plan(Map<String, Object> partner, String program, String multiplier, long perDollarTenths,
                        String team, String currency, Long teamPerDollar, Long teamBalance, String teamTier,
                        String biltMemberId, Map<String, Object> error) {
        static Plan fail(Map<String, Object> error) {
            return new Plan(null, null, null, 0, null, null, null, null, null, null, error);
        }
    }

    private Plan plan(String lavaFanId, String partnerId, String program) {
        if (program == null || !PROGRAMS.contains(program)) {
            return Plan.fail(LavaService.error("invalid_program", "program must be one of " + PROGRAMS));
        }
        Optional<Map<String, Object>> fan = identity.findFan(lavaFanId);
        Optional<Map<String, Object>> doc = fans.find(lavaFanId);
        if (fan.isEmpty() || doc.isEmpty()) {
            return Plan.fail(LavaService.error("fan_not_found", "No LAVA fan " + lavaFanId));
        }
        Optional<Map<String, Object>> partner = identity.findDiningPartner(partnerId);
        if (partner.isEmpty()) {
            return Plan.fail(LavaService.error("partner_not_found", "No dining partner " + partnerId));
        }
        long multTenths = Math.round(((Number) partner.get().get("points_multiplier")).doubleValue() * 10);
        String multiplier = multTenths % 10 == 0 ? (multTenths / 10) + "x" : (multTenths / 10.0) + "x";
        String team = (String) fan.get().get("team");

        if ("BILT".equals(program)) {
            Optional<Map<String, Object>> link = identity.findLinkByFan(lavaFanId);
            if (link.isEmpty()) {
                return Plan.fail(LavaService.error("not_linked",
                        lavaFanId + " is not linked to a Bilt member, so only team points can be earned."));
            }
            String scope = (String) link.get().get("consent_scope");
            if (!SCOPES_ALLOWING_BILT.contains(scope)) {
                return Plan.fail(LavaService.error("consent_scope_excludes_checkins",
                        "Consent scope '" + scope + "' does not cover sharing game-day activity with Bilt."));
            }
            return new Plan(partner.get(), program, multiplier, BILT_POINTS_PER_DOLLAR * multTenths, team,
                    "Bilt Points", null, null, null, (String) link.get().get("bilt_member_id"), null);
        }

        Optional<Map<String, Object>> teamProgram = identity.findTeamProgram(team);
        Map<String, Object> points = FanDocumentStore.asMap(doc.get().get("points"));
        if (teamProgram.isEmpty() || points == null || !(points.get("balance") instanceof Number balance)) {
            return Plan.fail(LavaService.error("points_not_set_up", lavaFanId + " has no team points yet"));
        }
        long perDollar = ((Number) teamProgram.get().get("points_per_dollar")).longValue();
        return new Plan(partner.get(), program, multiplier, perDollar * multTenths, team,
                (String) teamProgram.get().get("currency_name"), perDollar, balance.longValue(),
                (String) points.get("tier"), null, null);
    }

    private static void describe(Map<String, Object> out, Plan plan) {
        out.put("program", plan.program);
        out.put("currency", plan.currency);
        Map<String, Object> partner = new LinkedHashMap<>();
        partner.put("partner_id", plan.partner.get("partner_id"));
        partner.put("name", plan.partner.get("name"));
        partner.put("venue", plan.partner.get("venue"));
        partner.put("points_multiplier", plan.multiplier);
        out.put("dining_partner", partner);
        if (plan.biltMemberId != null) {
            out.put("bilt_member_id", plan.biltMemberId);
        }
        out.put("rate_notice", "MADE-UP earn rate and multiplier for a demo. Points stay in the chosen program.");
    }

    /**
     * Adds {@code delta} team points (negative to take back), clamped so the balance never drops below
     * 0, updates lifetime and tier, and appends a ledger entry. Saves the old points block and ledger
     * size in {@code before} for {@link #restore}. Returns the new balance and tier.
     */
    private Map<String, Object> changeTeamPoints(String lavaFanId, String team, long delta, String type,
                                                 String reason, String reference, String partnerId,
                                                 Map<String, Object> before) {
        List<Map<String, Object>> tiers = team == null ? List.of() : identity.loyaltyTiers(team);
        Map<String, Object> result = new LinkedHashMap<>();
        Optional<Map<String, Object>> updated = fans.update(lavaFanId, doc -> {
            Map<String, Object> points = FanDocumentStore.asMap(doc.get("points"));
            List<Object> ledger = FanDocumentStore.asList(doc.get("ledger"));
            if (ledger == null) {
                ledger = new ArrayList<>();
                doc.put("ledger", ledger);
            }
            before.put("points", new LinkedHashMap<>(points));
            before.put("ledger_size", ledger.size());

            long balance = ((Number) points.get("balance")).longValue();
            long lifetime = points.get("lifetime_earned") instanceof Number n ? n.longValue() : 0;
            long applied = delta >= 0 ? delta : -Math.min(-delta, balance);
            points.put("balance", balance + applied);
            points.put("lifetime_earned", Math.max(lifetime + delta, 0));
            String tier = tierFor(tiers, Math.max(lifetime + delta, 0));
            if (tier != null) {
                points.put("tier", tier);
            }
            if (applied != 0) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("date", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
                entry.put("type", type);
                entry.put("amount", applied);
                entry.put("reason", reason);
                entry.put("reference", reference);
                entry.put("partner_id", partnerId);
                ledger.add(entry);
            }
            result.put("balance", points.get("balance"));
            result.put("tier", points.get("tier"));
        });
        if (updated.isEmpty()) {
            throw new IllegalStateException("No LAVA fan document for " + lavaFanId);
        }
        return result;
    }

    /** Puts back the points block and ledger saved by {@link #changeTeamPoints}, if it ran. */
    private void restore(String lavaFanId, Map<String, Object> before) {
        if (before.isEmpty()) {
            return;
        }
        fans.update(lavaFanId, doc -> {
            doc.put("points", before.get("points"));
            List<Object> ledger = FanDocumentStore.asList(doc.get("ledger"));
            int size = (Integer) before.get("ledger_size");
            while (ledger != null && ledger.size() > size) {
                ledger.remove(ledger.size() - 1);
            }
        });
    }

    private static String tierFor(List<Map<String, Object>> tiers, long lifetime) {
        String tier = null;
        for (Map<String, Object> t : tiers) {
            if (((Number) t.get("min_lifetime_points")).longValue() <= lifetime) {
                tier = (String) t.get("tier_name");
            }
        }
        return tier;
    }

    private static Map<String, Object> duplicate(Map<String, Object> row) {
        Map<String, Object> out = LavaService.ok();
        out.put("reference", row.get("reference"));
        out.put("program", row.get("program"));
        out.put("points_earned", row.get("points"));
        out.put("earning", row);
        out.put("duplicate", true);
        return out;
    }

    private static String dollars(long cents) {
        return cents / 100 + "." + String.format("%02d", cents % 100);
    }
}

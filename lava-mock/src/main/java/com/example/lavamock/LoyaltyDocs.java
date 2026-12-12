/*
 * SIMULATED / MOCK DATA: fictional people, example.com emails, no real credentials.
 * Mock LAVA MCP server for the Bilt x LAVA hackathon prototype.
 * Team point currencies, balances and rewards are MADE UP.
 */
package com.example.lavamock;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Typed views of the team-points fields inside a fan document ({@code points}, {@code ledger},
 * {@code rewards_catalog}).
 *
 * <p>Every record ignores unknown properties, so per-fan extras (for example {@code points.streak}
 * on the Knicks fan) don't break parsing. Numbers use wrapper types ({@code Long}, not {@code long})
 * so that a missing field reads as {@code null} instead of a silent 0. All point amounts are whole
 * numbers; there is no floating point anywhere in the points math.
 */
public final class LoyaltyDocs {

    private LoyaltyDocs() {}

    /** {@code points}: the fan's balance in their team's own currency. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TeamPoints(
            @JsonProperty("currency") String currency,
            @JsonProperty("balance") Long balance,
            @JsonProperty("lifetime_earned") Long lifetimeEarned,
            @JsonProperty("tier") String tier,
            @JsonProperty("streak") Streak streak) {}

    /** Optional {@code points.streak}: consecutive home games checked in. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Streak(
            @JsonProperty("current_home_games") Integer currentHomeGames,
            @JsonProperty("best_home_games") Integer bestHomeGames) {}

    /**
     * One {@code ledger} entry. {@code amount} is signed: earn &gt; 0, redeem and exchange &lt; 0.
     * {@code exchangeId}, {@code biltPointsReceived} and {@code biltMemberId} appear only on exchanges.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LedgerEntry(
            @JsonProperty("date") String date,
            @JsonProperty("type") String type,
            @JsonProperty("amount") Long amount,
            @JsonProperty("reason") String reason,
            @JsonProperty("exchange_id") Long exchangeId,
            @JsonProperty("bilt_points_received") Long biltPointsReceived,
            @JsonProperty("bilt_member_id") String biltMemberId) {

        public static final String EARN = "earn";
        public static final String REDEEM = "redeem";
        public static final String EXCHANGE = "exchange";
    }

    /** One {@code rewards_catalog} item, priced in the team's currency. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Reward(
            @JsonProperty("reward_id") String rewardId,
            @JsonProperty("title") String title,
            @JsonProperty("points_cost") Long pointsCost,
            @JsonProperty("description") String description) {}

    private static final TypeReference<List<LedgerEntry>> LEDGER = new TypeReference<>() {};
    private static final TypeReference<List<Reward>> REWARDS = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    static TeamPoints points(JsonMapper mapper, Map<String, Object> doc) {
        Object raw = doc.get("points");
        return raw == null ? null : mapper.convertValue(raw, TeamPoints.class);
    }

    static List<LedgerEntry> ledger(JsonMapper mapper, Map<String, Object> doc) {
        Object raw = doc.get("ledger");
        return raw == null ? List.of() : mapper.convertValue(raw, LEDGER);
    }

    static List<Reward> rewards(JsonMapper mapper, Map<String, Object> doc) {
        Object raw = doc.get("rewards_catalog");
        return raw == null ? List.of() : mapper.convertValue(raw, REWARDS);
    }

    /** Record to a plain map (nulls dropped), for writing back into the Map-based document. */
    static Map<String, Object> toMap(JsonMapper mapper, Object record) {
        return mapper.convertValue(record, MAP);
    }
}

/*
 * SIMULATED / MOCK DATA: fictional people, example.com emails, no real credentials.
 * Mock LAVA MCP server for the Bilt x LAVA hackathon prototype.
 */
package com.example.lavamock;

import java.util.Optional;

/** Mock LAVA fan tiers, ordered so a higher rank unlocks every lower-tier offer. */
public enum Tier {
    SINGLE_GAME("Single Game", 1),
    MINI_PLAN("Mini Plan", 2),
    SEASON_TICKET("Season Ticket", 3);

    private final String label;
    private final int rank;

    Tier(String label, int rank) {
        this.label = label;
        this.rank = rank;
    }

    public String label() {
        return label;
    }

    public int rank() {
        return rank;
    }

    /** Case-insensitive lookup by display label, e.g. "Season Ticket". */
    public static Optional<Tier> fromLabel(String label) {
        if (label == null) {
            return Optional.empty();
        }
        for (Tier t : values()) {
            if (t.label.equalsIgnoreCase(label.trim())) {
                return Optional.of(t);
            }
        }
        return Optional.empty();
    }

    /** True if a fan at this tier may use an offer whose min_tier is {@code required}. */
    public boolean qualifiesFor(Tier required) {
        return this.rank >= required.rank;
    }
}

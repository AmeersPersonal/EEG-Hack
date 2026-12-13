/* SIMULATED / MOCK DATA: LAVA prices are made up and labeled simulated. Never a Bilt price. */
package com.example.lavamock.sports;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Deterministic simulated LAVA prices. The same inputs always give the same whole-dollar price, so
 * the demo is repeatable. Every result carries simulated=true and price_source "simulated" (or
 * "scraped" when a public page showed the price). These are US dollars only: they are never Bilt
 * prices and never convert to or from Bilt Points or team points.
 */
public final class LavaPrices {
    public static final String NOTICE = "SIMULATED LAVA price for the demo. Not a Bilt price, not live inventory.";

    private LavaPrices() {
    }

    /** Stable 0..1 fraction from a seed string (FNV-1a + murmur finalizer, JVM independent). */
    static double fraction(String seed) {
        long h = 0xcbf29ce484222325L;
        for (byte b : seed.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            h = (h ^ (b & 0xff)) * 0x100000001b3L;
        }
        h ^= h >>> 33;
        h *= 0xff51afd7ed558ccdL;
        h ^= h >>> 33;
        return (h >>> 11) / (double) (1L << 53);
    }

    /** Whole dollars in cents, between min and max (both in dollars). */
    private static long dollars(double value, int min, int max) {
        return Math.round(Math.max(min, Math.min(max, value))) * 100L;
    }

    /**
     * Simulated ticket price for one game: seeded by game id, then varied by league range (NBA
     * $45-$250, MLB $15-$120, NFL $85-$400, NHL $40-$220, MLS $30-$180, others $25-$150), venue, weekend vs weekday and days until the game.
     */
    public static long ticketCents(String gameId, String league, String venueId, LocalDate day, LocalDate today) {
        int min, max;
        switch (league == null ? "" : league.toUpperCase(Locale.ROOT)) {
            case "NBA" -> { min = 45; max = 250; }
            case "MLB" -> { min = 15; max = 120; }
            case "NFL" -> { min = 85; max = 400; }
            case "NHL" -> { min = 40; max = 220; }
            case "MLS" -> { min = 30; max = 180; }
            default -> { min = 25; max = 150; }
        }
        double r = fraction("ticket:" + gameId);
        double price = min + r * r * (max - min) * 0.7; // most seats cheap, a few expensive
        String venue = venueId == null ? "" : venueId;
        if (venue.contains("nyc") || venue.contains("la-")) price *= 1.3;
        else if (venue.contains("mia")) price *= 1.1;
        if (day != null) {
            DayOfWeek dow = day.getDayOfWeek();
            if (dow == DayOfWeek.FRIDAY || dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) price *= 1.15;
            if (today != null) {
                long days = ChronoUnit.DAYS.between(today, day);
                if (days >= 0 && days <= 2) price *= 1.2;
                else if (days <= 7) price *= 1.1;
                else if (days > 21) price *= 0.95;
            }
        }
        return dollars(price, min, max);
    }

    /** Simulated price for a perk, pass or concession, picked by keywords in its name. */
    public static long itemCents(String id, String name) {
        String n = (name == null ? "" : name).toLowerCase(Locale.ROOT);
        int min, max;
        if (n.contains("lounge") || n.contains("club") || n.contains("suite")) { min = 60; max = 150; }
        else if (n.contains("parking") || n.contains("garage")) { min = 25; max = 45; }
        else if (n.contains("coffee") || n.contains("cafecito") || n.contains("water") || n.contains("soda")) { min = 4; max = 8; }
        else if (n.contains("beer") || n.contains("drink") || n.contains("bar") || n.contains("cocktail")) { min = 12; max = 22; }
        else if (n.contains("jersey") || n.contains("merch") || n.contains("store") || n.contains("hat")) { min = 30; max = 120; }
        else if (n.contains("meet") || n.contains("courtside") || n.contains("tour") || n.contains("vip")) { min = 75; max = 250; }
        else { min = 9; max = 25; } // food stands and other concessions
        return dollars(min + fraction("item:" + id) * (max - min), min, max);
    }

    /** The labeled price object attached to LAVA data. sourceUrl may be null. */
    public static Map<String, Object> label(long cents, String source, String sourceUrl) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("price_cents", cents);
        out.put("currency", "USD");
        out.put("price_source", source);
        if (sourceUrl != null) out.put("source_url", sourceUrl);
        out.put("simulated", true);
        out.put("notice", NOTICE);
        return out;
    }
}

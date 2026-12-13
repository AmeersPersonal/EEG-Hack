/* SIMULATED / MOCK DATA: fictional restaurants near each venue for the demo. Not real businesses. */
package com.example.lavamock.sports;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic SIMULATED restaurants a short walk from a venue: 3 to 5 per venue, always at least
 * one for before the game and one for after. Names (prefix + type) are fictional (not real businesses), so nothing
 * here claims a real menu, price or opening time. Real restaurants come from Bilt when signed in.
 */
public final class NearbyDining {
    public static final String NOTICE = "SIMULATED restaurants for the demo: fictional names near the venue, "
            + "not real businesses. Real restaurants and open tables come from Bilt when signed in.";

    /** First word of a name; combined with a restaurant type so names rarely repeat across venues. */
    private static final String[] PREFIX = {
        "Gate 4", "Box Score", "Overtime", "Halftime", "Bullpen", "Seventh Inning", "Tip-Off", "Penalty Box",
        "Home Plate", "Fast Break", "Corner Kick", "Huddle", "Sweet Spot", "Double Play", "Hat Trick",
        "Free Throw", "Last Call", "Red Zone", "Shot Clock", "Grandstand", "Extra Innings", "Full Count",
        "Power Play", "Golden Goal",
    };

    /** type (second part of the name), cuisine, best_for (pre-game | post-game). */
    private static final String[][] POOL = {
        {"Tacos", "Mexican", "pre-game"},
        {"Grill", "American", "pre-game"},
        {"Pizza", "Pizza", "pre-game"},
        {"Taproom", "Gastropub", "post-game"},
        {"Noodle Bar", "Asian", "pre-game"},
        {"BBQ", "Barbecue", "pre-game"},
        {"Deli", "Deli", "pre-game"},
        {"Burgers", "Burgers", "pre-game"},
        {"Pub", "Pub", "post-game"},
        {"Diner", "Diner", "pre-game"},
        {"Poke", "Poke", "pre-game"},
        {"Cantina", "Latin", "pre-game"},
        {"Steakhouse", "Steakhouse", "pre-game"},
        {"Creamery", "Dessert", "post-game"},
        {"Dumplings", "Chinese", "pre-game"},
        {"Wings", "Wings", "post-game"},
        {"Falafel", "Mediterranean", "pre-game"},
        {"Lounge", "Cocktail bar", "post-game"},
        {"Ramen", "Ramen", "pre-game"},
        {"Sushi", "Sushi", "pre-game"},
        {"Gelato", "Dessert", "post-game"},
        {"Espresso Bar", "Coffee and dessert", "post-game"},
    };

    private NearbyDining() {
    }

    /** 3 to 5 SIMULATED restaurants near the venue, closest first, same answer every time. */
    public static List<Map<String, Object>> forVenue(String venueId, String venueName) {
        String seed = venueId != null ? venueId : String.valueOf(venueName);
        int count = 3 + (int) (LavaPrices.fraction("dining-count:" + seed) * 3); // 3, 4 or 5
        List<Integer> picked = new ArrayList<>();
        boolean pre = false, post = false;
        for (int i = 0; picked.size() < count && i < 200; i++) {
            int index = (int) (LavaPrices.fraction("dining:" + seed + ":" + i) * POOL.length);
            if (picked.contains(index)) continue;
            boolean isPost = "post-game".equals(POOL[index][2]);
            int left = count - picked.size();
            // Keep room for at least one pre-game and one post-game spot.
            if (left == 1 && ((!pre && isPost) || (!post && !isPost))) continue;
            picked.add(index);
            pre |= !isPost;
            post |= isPost;
        }
        List<Integer> prefixes = new ArrayList<>();
        for (int i = 0; prefixes.size() < picked.size() && i < 200; i++) {
            int index = (int) (LavaPrices.fraction("dining-prefix:" + seed + ":" + i) * PREFIX.length);
            if (!prefixes.contains(index)) prefixes.add(index);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (int n = 0; n < picked.size(); n++) {
            String[] r = POOL[picked.get(n)];
            String name = PREFIX[prefixes.get(n)] + " " + r[0];
            int walk = 2 + n + (int) (LavaPrices.fraction("walk:" + seed + ":" + n) * 2); // 2-8 min, rising
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", "sim-dine-" + seed + "-" + n);
            row.put("name", name);
            row.put("cuisine", r[1]);
            row.put("best_for", r[2]);
            row.put("walk_minutes", walk);
            row.put("distance_m", walk * 80);
            row.put("near", venueName);
            row.put("simulated", true);
            out.add(row);
        }
        return out;
    }
}

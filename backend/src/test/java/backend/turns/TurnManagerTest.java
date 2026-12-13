package backend.turns;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import backend.gaps.GapLog;

/**
 * ============================================================================
 * @file: TurnManagerTest
 * @module: turns
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Exercise model parsing without external services.
 * [CLIENT / PRODUCT SUMMARY]:
 *   Keep the concierge usable with incomplete replies.
 * ============================================================================
 */
class TurnManagerTest {
    private final TurnManager manager = new TurnManager(null, null, null, new GapLog(), null, "demo");

    /**
     * ============================================================================
     * @function: fallsBackToText
     * @module: turns
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Verify malformed forms and offers produce a usable field.
     * [CLIENT / PRODUCT SUMMARY]:
     *   Members can continue typing after a bad response.
     * ============================================================================
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "bad reply", "{\"question\":{\"prompt\":\"When?\"}}", "{\"question\":{\"fields\":[]}}",
        "{\"question\":{\"fields\":[null]}}", "{\"question\":{\"fields\":[{\"id\":\"a\",\"type\":\"choice\"}]}}",
        "{\"kind\":\"offer\",\"offer\":{\"title\":\"Dinner\",\"id\":\"a\",\"partner\":\"LAVA\",\"priceCents\":12.5}}"
    })
    void fallsBackToText(String raw) {
        var turn = manager.parse("demo", raw);
        assertEquals("question", turn.kind());
        assertEquals("text", turn.question().fields().getFirst().type());
    }

    private static String offer(String partner, String source, long cents) {
        return "{\"kind\":\"offer\",\"offer\":{\"id\":\"o\",\"title\":\"T\",\"partner\":\"" + partner
                + "\",\"priceCents\":" + cents + ",\"priceSource\":\"" + source + "\",\"simulated\":false}}";
    }

    @org.junit.jupiter.api.Test
    void keepsOnlyBiltPricesSeenInBiltData() {
        var evidence = new TurnManager.Evidence();
        evidence.bilt(java.util.List.of("{\"offers\":[{\"price_per_night\":\"$485.46\"}],"
                + "\"pricing\":[{\"amount\":39,\"pricingType\":\"CC\"},{\"amount\":3900,\"pricingType\":\"PWP\"}]}"));
        assertEquals(48546L, manager.parse("d", offer("BILT", "bilt", 48546), evidence).offer().priceCents());
        assertEquals(3900L, evidence.biltPoints.stream().filter(p -> p == 3900).findFirst().orElseThrow());
        assertEquals(3900L, manager.parse("d", offer("BILT", "bilt", 3900), evidence).offer().priceCents());
        var invented = manager.parse("d", offer("BILT", "bilt", 45000), evidence).offer();
        assertNull(invented.priceCents());
        assertNull(invented.priceSource());
        assertNull(manager.parse("d", offer("BILT", "simulated", 48546), evidence).offer().priceCents());
    }

    @org.junit.jupiter.api.Test
    void memberSpendMustBeWhatTheMemberTyped() {
        var evidence = new TurnManager.Evidence();
        evidence.member("Planned spend: $60");
        var dinner = manager.parse("d", offer("BILT", "member_spend", 6000), evidence).offer();
        assertEquals(6000L, dinner.priceCents());
        assertEquals("member_spend", dinner.priceSource());
        assertNull(manager.parse("d", offer("BILT", "member_spend", 7000), evidence).offer().priceCents());
    }

    @org.junit.jupiter.api.Test
    void lavaPricesAreAlwaysSimulated() {
        var ticket = manager.parse("d", offer("LAVA", "simulated", 9500)).offer();
        assertEquals("simulated", ticket.priceSource());
        assertTrue(ticket.simulated());
        assertEquals("question", manager.parse("d", offer("LAVA", "bilt", 9500)).kind());
        var evidence = new TurnManager.Evidence();
        evidence.member("about $45");
        var meal = manager.parse("d", offer("LAVA", "member_spend", 4500), evidence).offer();
        assertEquals(4500L, meal.priceCents());
        assertEquals("member_spend", meal.priceSource());
        assertTrue(meal.simulated());
        assertNull(manager.parse("d", offer("LAVA", "member_spend", 9900), evidence).offer().priceCents());
        assertEquals("question", manager.parse("d", offer("BILT", "guess", 9500)).kind());
    }
}

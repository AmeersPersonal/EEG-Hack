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
}

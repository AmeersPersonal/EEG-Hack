package backend.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * ============================================================================
 * @file: ProductSuggestionTest
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Unit test of ranking against the bundled sample data.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Automated proof that suggestions follow tastes and similar shoppers.
 * ============================================================================
 */
class ProductSuggestionTest {

    /**
     * ============================================================================
     * @function: ranksByTasteAndPeers
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A music fan who bought the jazz ticket gets the cocktail bar first and never the ticket
     *   again; an empty profile still gets three popular picks.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   New members get suggestions too.
     * ============================================================================
     */
    @Test
    void ranksByTasteAndPeers() {
        ProductSuggestion suggestions = new ProductSuggestion();
        var picks = suggestions.suggest(new ProductSuggestion.Shopper(
                List.of("Music", "nightlife"), List.of("jazz-ticket")));
        assertEquals("cocktail-bar", picks.get(0).id());
        assertFalse(picks.stream().anyMatch(p -> p.id().equals("jazz-ticket")));

        var cold = suggestions.suggest(new ProductSuggestion.Shopper(null, null));
        assertEquals(3, cold.size());
        assertEquals("dinner-credit", cold.get(0).id());
    }
}

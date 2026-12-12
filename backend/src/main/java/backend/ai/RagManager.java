package backend.ai;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.stereotype.Component;

import backend.adapters.LavaConnector;

/**
 * ============================================================================
 * @file: RagManager
 * @module: ai
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Keyword-overlap retrieval over adapter events. No embeddings or external calls.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Gives the concierge relevant events to mention instead of making them up.
 * ============================================================================
 */
@Component
public class RagManager {

    private static final Set<String> GENERAL = Set.of("event", "events", "happening", "tonight", "week", "weekend");

    private final LavaConnector lava;

    /**
     * ============================================================================
     * @function: RagManager
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Constructor injection.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    public RagManager(LavaConnector lava) {
        this.lava = lava;
    }

    /**
     * ============================================================================
     * @function: retrieve
     * @module: ai
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Up to 3 events sharing words (4+ letters) with the query, best first, one line each. A
     *   general question (events, happening, week...) with no match returns the soonest ones.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Finds events that match what the member asked.
     * ============================================================================
     */
    public List<String> retrieve(String query) {
        List<String> words = Arrays.stream(query.toLowerCase(Locale.ROOT).split("\\W+"))
                .filter(w -> w.length() >= 4).distinct().toList();
        record Scored(LavaConnector.Event event, long score) {
        }
        return lava.events().stream()
                .map(e -> {
                    String text = String.join(" ", e.name(), e.venue(), e.city(), e.perk()).toLowerCase(Locale.ROOT);
                    return new Scored(e, words.stream().filter(text::contains).count());
                })
                .filter(s -> s.score() > 0 || words.stream().anyMatch(GENERAL::contains))
                .sorted(Comparator.comparingLong(Scored::score).reversed()
                        .thenComparing(s -> s.event().date()))
                .limit(3)
                .map(s -> String.format("%s at %s, %s on %s. Perk: %s%s", s.event().name(), s.event().venue(),
                        s.event().city(), s.event().date(), s.event().perk(),
                        s.event().sample() ? " [SAMPLE DATA]" : ""))
                .toList();
    }
}

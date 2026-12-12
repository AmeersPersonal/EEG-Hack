package backend.turns;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * ============================================================================
 * @file: TurnController
 * @module: turns
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   POST /turns {conversationId?, message?, answers?, action?, offerTitle?} -> Turn.
 *   Turns the structured input into one plain user message for TurnManager:
 *     answers {label: value}          -> "Label: value; ..."
 *     action "add" | "skip" + title   -> "Added X to my cart. Next." / "Skip X. Next."
 *   Input capped at 4000 characters (400).
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   The Continue / Add / Skip buttons on the main page.
 * ============================================================================
 */
@RestController
public class TurnController {

    record TurnRequest(String conversationId, String message, Map<String, Object> answers, String action,
                       String offerTitle) {
    }

    private final TurnManager turns;

    /**
     * ============================================================================
     * @function: TurnController
     * @module: turns
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Injects TurnManager.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wires up the main-page concierge.
     * ============================================================================
     */
    TurnController(TurnManager turns) {
        this.turns = turns;
    }

    /**
     * ============================================================================
     * @function: next
     * @module: turns
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Builds the user message from the request and returns the next Turn.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Sends the member's answer or choice and gets the next step.
     * ============================================================================
     */
    @PostMapping(path = "/turns", consumes = MediaType.APPLICATION_JSON_VALUE)
    TurnManager.Turn next(@RequestBody TurnRequest request) {
        String message = toMessage(request);
        if (message.length() > 4000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Keep it under 4000 characters.");
        }
        return turns.next(request.conversationId(), message);
    }

    static String toMessage(TurnRequest r) {
        String title = r.offerTitle() == null ? "that" : r.offerTitle();
        if ("add".equals(r.action())) {
            return "Added " + title + " to my cart. Next.";
        }
        if ("skip".equals(r.action())) {
            return "Skip " + title + ". Next.";
        }
        if (r.answers() != null && !r.answers().isEmpty()) {
            Map<String, Object> answers = new LinkedHashMap<>(r.answers());
            String joined = answers.entrySet().stream()
                    .map(e -> e.getKey() + ": " + e.getValue())
                    .collect(Collectors.joining("; "));
            return r.message() == null || r.message().isBlank() ? joined : r.message() + " (" + joined + ")";
        }
        return r.message() == null ? "" : r.message().strip();
    }
}

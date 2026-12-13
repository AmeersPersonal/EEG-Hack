package backend.gameday;

import java.util.Map;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * ============================================================================
 * @file: GameDayController
 * @module: gameday
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   POST /gameday/{fanId}/plan. Requires X-Concierge so a cross-site form cannot spend the
 *   member's Bilt rate limit. Read-only: records no check-in and books nothing.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   The app's "plan my game day" button.
 * ============================================================================
 */
@RestController
public class GameDayController {

    private static final int DEFAULT_PARTY_SIZE = 2;

    private final GameDayPlanner planner;

    /**
     * ============================================================================
     * @function: GameDayController
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Constructor injection.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    GameDayController(GameDayPlanner planner) {
        this.planner = planner;
    }

    /**
     * ============================================================================
     * @function: PlanRequest
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Body: venue (required), partySize (optional, default 2, 1-20).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Where the game is and how many are eating.
     * ============================================================================
     */
    record PlanRequest(String venue, Integer partySize) {
    }

    /**
     * ============================================================================
     * @function: plan
     * @module: gameday
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Delegates to GameDayPlanner.plan. 400 bad venue or party size, 404 unknown fan, 503 demo
     *   data off. Bilt problems are inside the reply, not errors.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Returns the night's plan.
     * ============================================================================
     */
    @PostMapping("/gameday/{fanId}/plan")
    Map<String, Object> plan(@RequestHeader("X-Concierge") String marker, @PathVariable String fanId,
                             @RequestBody PlanRequest request) {
        int partySize = request.partySize() == null ? DEFAULT_PARTY_SIZE : request.partySize();
        return planner.plan(fanId, request.venue(), partySize);
    }
}

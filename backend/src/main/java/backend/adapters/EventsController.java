package backend.adapters;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ============================================================================
 * @file: EventsController
 * @module: adapters
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   GET /events -> LavaConnector.events(). Read-only public schedules or labeled samples.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   The list of upcoming LAVA games and perks.
 * ============================================================================
 */
@RestController
public class EventsController {

    private final LavaConnector lava;

    /**
     * ============================================================================
     * @function: EventsController
     * @module: adapters
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Injects LavaConnector.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wires up the events list.
     * ============================================================================
     */
    public EventsController(LavaConnector lava) {
        this.lava = lava;
    }

    /**
     * ============================================================================
     * @function: events
     * @module: adapters
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Returns every event; each carries sample=true while data is simulated.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows what's coming up.
     * ============================================================================
     */
    @GetMapping("/events")
    public List<LavaConnector.Event> events() {
        return lava.events();
    }
}

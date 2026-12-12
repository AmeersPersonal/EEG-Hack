package backend.adapters;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * ============================================================================
 * @file: LavaConnector
 * @module: adapters
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Loads LAVA events from classpath lava-sample.json. SAMPLE DATA: no live feed exists.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Shows how LAVA events and venues would appear in a member's plans (demo data).
 * ============================================================================
 */
@Component
public class LavaConnector {

    /**
     * ============================================================================
     * @function: Event
     * @module: adapters
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One event record; sample is always true for bundled data.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   An event a member could attend.
     * ============================================================================
     */
    public record Event(String id, String name, String venue, String city, String date, String perk, boolean sample) {
    }

    private final List<Event> events;

    /**
     * ============================================================================
     * @function: LavaConnector
     * @module: adapters
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Reads the sample file once; fails startup if it is unreadable.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Loads the demo events.
     * ============================================================================
     */
    public LavaConnector() {
        try (InputStream in = new ClassPathResource("lava-sample.json").getInputStream()) {
            events = JsonMapper.builder().build().readValue(in, new TypeReference<List<Event>>() {
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * ============================================================================
     * @function: events
     * @module: adapters
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   All loaded events, immutable.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   What is on.
     * ============================================================================
     */
    public List<Event> events() {
        return List.copyOf(events);
    }
}

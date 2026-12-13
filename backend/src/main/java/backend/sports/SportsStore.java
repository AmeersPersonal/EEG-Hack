package backend.sports;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import com.example.lavamock.sports.SportsCatalog;
import com.example.lavamock.sports.SportsPaths;
import java.util.function.Supplier;

import java.time.*;
import java.util.*;

/**
 * ============================================================================
 * @file: SportsStore.java
 * @module: sports
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Adapts LAVA catalog failures to HTTP status codes.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Connects games with venue, food and ticket details.
 * ============================================================================
 */
@Component
public class SportsStore {
    private final SportsCatalog catalog;

    /**
     * ============================================================================
     * @function: SportsStore
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Injects the LAVA public catalog path.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Reads games imported by LAVA.
     * ============================================================================
     */
    public SportsStore(@Value("${SPORTS_DB_PATH:}") String override) {
        catalog = new SportsCatalog(SportsPaths.database(override));
    }

    /**
     * ============================================================================
     * @function: call
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Maps missing, invalid and unavailable data to 404, 400 and 503.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Explains when the selected data is unavailable.
     * ============================================================================
     */
    private <T> T call(Supplier<T> request) {
        try {
            return request.get();
        } catch (SportsCatalog.Unavailable e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        } catch (NoSuchElementException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    /**
     * ============================================================================
     * @function: games
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Delegates to SportsCatalog.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Find the team schedule.
     * ============================================================================
     */
    public List<Map<String,Object>> games(LocalDate from, LocalDate to, String league, String team) {
        return call(() -> catalog.games(from, to, league, team));
    }

    /**
     * ============================================================================
     * @function: venue
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Delegates to SportsCatalog.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   See venue amenities.
     * ============================================================================
     */
    public Map<String,Object> venue(String id) {
        return call(() -> catalog.venue(id));
    }

    /**
     * ============================================================================
     * @function: detail
     * @module: sports
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Delegates to SportsCatalog.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   View one game.
     * ============================================================================
     */
    public Map<String,Object> detail(String id) {
        return call(() -> catalog.detail(id));
    }
}

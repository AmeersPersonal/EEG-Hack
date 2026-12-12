package backend.health;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ============================================================================
 * @file: HealthController
 * @module: health
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Unauthenticated liveness endpoint.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Shows whether the service is up.
 * ============================================================================
 */
@RestController
public class HealthController {

    /**
     * ============================================================================
     * @function: health
     * @module: health
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /health. Returns 200 with {"status":"ok"}. No side effects or external calls.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A quick check that the concierge is running.
     * ============================================================================
     */
    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "ok");
    }
}

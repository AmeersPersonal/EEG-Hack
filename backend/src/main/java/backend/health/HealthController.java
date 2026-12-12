package backend.health;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import backend.auth.TokenManager;

/**
 * ============================================================================
 * @file: HealthController
 * @module: health
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   GET /health liveness probe. Always 200 while the app is up; also reports whether
 *   a Bilt member is signed in. No secrets.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Lets the app show "Backend connected".
 * ============================================================================
 */
@RestController
public class HealthController {

    private final TokenManager tokens;

    /**
     * ============================================================================
     * @function: HealthController
     * @module: health
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Injects the token manager to report sign-in state.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wires up the status check.
     * ============================================================================
     */
    public HealthController(TokenManager tokens) {
        this.tokens = tokens;
    }

    /**
     * ============================================================================
     * @function: health
     * @module: health
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Returns {"status":"UP","biltSignedIn":bool}.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Answers "is the concierge running?".
     * ============================================================================
     */
    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("status", "UP", "biltSignedIn", tokens.signedIn());
    }
}

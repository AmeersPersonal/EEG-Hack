package backend.auth;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ============================================================================
 * @file: AuthController
 * @module: auth
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   HTTP face of TokenManager: GET /auth/status, GET /auth/login (302 to Bilt's consent
 *   page), POST /auth/logout. Never returns a token.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   The "Sign in with Bilt" button and the connected badge.
 * ============================================================================
 */
@RestController
public class AuthController {

    private final TokenManager tokens;

    /**
     * ============================================================================
     * @function: AuthController
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Injects TokenManager.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wires up sign-in.
     * ============================================================================
     */
    public AuthController(TokenManager tokens) {
        this.tokens = tokens;
    }

    /**
     * ============================================================================
     * @function: status
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   {"signedIn": bool}.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Tells the app whether to show "Sign in with Bilt".
     * ============================================================================
     */
    @GetMapping("/auth/status")
    public Map<String, Boolean> status() {
        return Map.of("signedIn", tokens.signedIn());
    }

    /**
     * ============================================================================
     * @function: login
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   302 to Bilt's authorize URL with PKCE; Bilt returns to localhost:45454/callback.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Sends the member to Bilt to approve access.
     * ============================================================================
     */
    @GetMapping("/auth/login")
    public ResponseEntity<Void> login() {
        return ResponseEntity.status(HttpStatus.FOUND).location(tokens.startLogin()).build();
    }

    /**
     * ============================================================================
     * @function: logout
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Drops tokens; 204.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Disconnects Bilt.
     * ============================================================================
     */
    @PostMapping("/auth/logout")
    public ResponseEntity<Void> logout() {
        tokens.signOut();
        return ResponseEntity.noContent().build();
    }
}

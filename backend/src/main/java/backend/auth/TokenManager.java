package backend.auth;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * ============================================================================
 * @file: TokenManager
 * @module: auth
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Holds one signed-in member's OIDC tokens in memory only. Refreshes lazily once the access
 *   token is within 2 minutes of expiry (T+13m for 15m tokens). A 5xx or unreachable token
 *   endpoint is tolerated until the token expires. Never logs tokens.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Keeps a member signed in safely without ever writing their credentials to disk.
 * ============================================================================
 */
@Component
public class TokenManager {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration REFRESH_MARGIN = Duration.ofMinutes(2);
    private static final Duration RETRY_PAUSE = Duration.ofSeconds(30);

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final URI tokenEndpoint;
    private final String clientId;
    private final Clock clock;

    private String accessToken;
    private String refreshToken;
    private Instant expiresAt;
    private Instant retryRefreshAt = Instant.MIN;
    private long generation;

    /**
     * ============================================================================
     * @function: TokenManager (Spring)
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Builds from configuration with the system clock.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    @Autowired
    TokenManager(@Value("${bilt.oidc.token-endpoint}") URI tokenEndpoint,
                 @Value("${bilt.oidc.client-id}") String clientId) {
        this(tokenEndpoint, clientId, Clock.systemUTC());
    }

    /**
     * ============================================================================
     * @function: TokenManager (testable)
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Same, with an explicit clock.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Lets tests prove expiry handling.
     * ============================================================================
     */
    public TokenManager(URI tokenEndpoint, String clientId, Clock clock) {
        this.tokenEndpoint = tokenEndpoint;
        this.clientId = clientId;
        this.clock = clock;
    }

    /**
     * ============================================================================
     * @function: exchangeCode
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   authorization_code grant with the PKCE verifier. Starts a new sign-in generation.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Finishes signing the member in.
     * ============================================================================
     */
    public synchronized void exchangeCode(String code, String verifier, String redirectUri) {
        requestTokens(Map.of("grant_type", "authorization_code", "client_id", clientId,
                "code", code, "code_verifier", verifier, "redirect_uri", redirectUri));
        generation++;
    }

    /**
     * ============================================================================
     * @function: accessToken
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Returns a valid token, refreshing if near expiry. 401 if not signed in or refresh is rejected.
     *   If the refresh fails with 502 (5xx, network error, timeout) and the token has not expired,
     *   returns it and sends no new refresh for 30s, so callers do not queue on a slow endpoint.
     *   Once expired, every call tries to refresh and the error propagates.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The member is not asked to sign in again every 15 minutes, and a brief Bilt sign-in outage
     *   does not interrupt them while their current session is still good.
     * ============================================================================
     */
    public synchronized String accessToken() {
        if (accessToken == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Not signed in to Bilt. Open /auth/login.");
        }
        Instant now = clock.instant();
        boolean refreshDue = !now.isBefore(expiresAt.minus(REFRESH_MARGIN));
        boolean pausedAfterFailure = now.isBefore(retryRefreshAt) && now.isBefore(expiresAt);
        if (refreshDue && !pausedAfterFailure) {
            if (refreshToken == null) {
                signOut();
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Bilt session expired. Sign in again.");
            }
            try {
                requestTokens(Map.of("grant_type", "refresh_token", "client_id", clientId,
                        "refresh_token", refreshToken));
            } catch (ResponseStatusException e) {
                // Read the clock again: a slow failure can outlast the token. A 401 has already cleared expiresAt.
                Instant failedAt = clock.instant();
                if (e.getStatusCode() != HttpStatus.BAD_GATEWAY || !failedAt.isBefore(expiresAt)) {
                    throw e;
                }
                retryRefreshAt = failedAt.plus(RETRY_PAUSE);
            }
        }
        return accessToken;
    }

    /**
     * ============================================================================
     * @function: signedIn
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   True if tokens are held. No network call.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Is the member signed in?
     * ============================================================================
     */
    public synchronized boolean signedIn() {
        return accessToken != null;
    }

    /**
     * ============================================================================
     * @function: generation
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Changes on every sign-in and sign-out so other modules can drop member-scoped state.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One member never sees another's conversation or data.
     * ============================================================================
     */
    public synchronized long generation() {
        return generation;
    }

    /**
     * ============================================================================
     * @function: signOut
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Discards tokens from memory and bumps the generation.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Signs the member out.
     * ============================================================================
     */
    public synchronized void signOut() {
        accessToken = null;
        refreshToken = null;
        expiresAt = null;
        generation++;
    }

    /**
     * ============================================================================
     * @function: requestTokens
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Form POST to the token endpoint. Stores rotated tokens. 4xx signs out; errors never include bodies.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Talks to Bilt's sign-in service.
     * ============================================================================
     */
    private void requestTokens(Map<String, String> form) {
        String body = form.entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpRequest request = HttpRequest.newBuilder(tokenEndpoint)
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                if (response.statusCode() < 500) {
                    signOut();
                    throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                            "Bilt rejected the sign-in (HTTP " + response.statusCode() + "). Sign in again.");
                }
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Bilt sign-in service error.");
            }
            JsonNode json = JSON.readTree(response.body());
            accessToken = json.required("access_token").asString();
            refreshToken = json.path("refresh_token").asString(refreshToken);
            expiresAt = clock.instant().plusSeconds(json.path("expires_in").asLong(900));
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not reach Bilt sign-in.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Interrupted.", e);
        }
    }
}

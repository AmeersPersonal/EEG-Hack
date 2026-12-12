package backend.auth;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import jakarta.annotation.PreDestroy;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * ============================================================================
 * @file: TokenManager
 * @module: auth
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Bilt member sign-in with OAuth 2.0 Authorization Code + PKCE (S256) for the public
 *   client "hackathon-connector". startLogin() makes a verifier/state and starts a tiny
 *   loopback server on :45454 (the only redirect Bilt allows); /callback checks state,
 *   exchanges the code, then sends the browser back to the frontend. Tokens live only in
 *   memory, are never logged, and are refreshed proactively at T+13m of their 15m life.
 *   generation() bumps on every sign-in/out so MCP sessions and chats reset.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   "Sign in with Bilt": the member approves access on Bilt's own page, and the
 *   concierge can then read their real account. Nothing is stored on disk.
 * ============================================================================
 */
@Component
public class TokenManager {

    private static final Logger LOG = LoggerFactory.getLogger(TokenManager.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration REFRESH_AFTER = Duration.ofMinutes(13);

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final URI authUrl;
    private final URI tokenUrl;
    private final String clientId;
    private final int callbackPort;
    private final String redirectUri;
    private final String returnUrl;

    private HttpServer callbackServer;
    private final Map<String, String> pending = new HashMap<>();
    private String accessToken;
    private String refreshToken;
    private Instant refreshAt;
    private long generation;

    /**
     * ============================================================================
     * @function: TokenManager
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Reads bilt.oauth.* settings. The redirect URI is fixed to localhost:<port>/callback.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Prepares Bilt sign-in.
     * ============================================================================
     */
    public TokenManager(@Value("${bilt.oauth.auth-url}") URI authUrl,
                        @Value("${bilt.oauth.token-url}") URI tokenUrl,
                        @Value("${bilt.oauth.client-id}") String clientId,
                        @Value("${bilt.oauth.callback-port}") int callbackPort,
                        @Value("${bilt.oauth.return-url}") String returnUrl) {
        this.authUrl = authUrl;
        this.tokenUrl = tokenUrl;
        this.clientId = clientId;
        this.callbackPort = callbackPort;
        this.redirectUri = "http://localhost:" + callbackPort + "/callback";
        this.returnUrl = returnUrl;
    }

    /**
     * ============================================================================
     * @function: startLogin
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Creates a PKCE verifier + state, opens the :45454 callback listener if needed,
     *   and returns Bilt's authorize URL. Keeps at most 5 pending logins.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Starts "Sign in with Bilt".
     * ============================================================================
     */
    public synchronized URI startLogin() {
        ensureCallbackServer();
        String verifier = randomToken(48);
        String state = randomToken(24);
        if (pending.size() >= 5) {
            pending.clear();
        }
        pending.put(state, verifier);
        String query = "response_type=code"
                + "&client_id=" + enc(clientId)
                + "&redirect_uri=" + enc(redirectUri)
                + "&scope=" + enc("openid offline_access")
                + "&state=" + enc(state)
                + "&code_challenge=" + enc(challenge(verifier))
                + "&code_challenge_method=S256";
        return URI.create(authUrl + "?" + query);
    }

    /**
     * ============================================================================
     * @function: accessToken
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Current access token, refreshed first if it is 13+ minutes old. 401 when no one is
     *   signed in or the refresh fails (then the member is signed out).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Hands the concierge a valid pass to the member's Bilt data.
     * ============================================================================
     */
    public synchronized String accessToken() {
        if (accessToken == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sign in with Bilt first.");
        }
        if (Instant.now().isAfter(refreshAt)) {
            if (refreshToken == null || !exchange("grant_type=refresh_token&client_id=" + enc(clientId)
                    + "&refresh_token=" + enc(refreshToken))) {
                signOut();
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Bilt sign-in expired; sign in again.");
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
     *   True while an access token is held.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Whether a Bilt member is connected.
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
     *   Counter bumped on every sign-in and sign-out; callers reset per-member state when it changes.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Makes sure one member's chat never carries over to another.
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
     *   Drops tokens from memory and bumps the generation.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Disconnects the member's Bilt account.
     * ============================================================================
     */
    public synchronized void signOut() {
        accessToken = null;
        refreshToken = null;
        refreshAt = null;
        generation++;
    }

    /**
     * ============================================================================
     * @function: shutdown
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Stops the loopback callback listener with the app.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Cleans up on shutdown.
     * ============================================================================
     */
    @PreDestroy
    public synchronized void shutdown() {
        if (callbackServer != null) {
            callbackServer.stop(0);
        }
    }

    private void ensureCallbackServer() {
        if (callbackServer != null) {
            return;
        }
        try {
            callbackServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), callbackPort), 0);
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Port " + callbackPort + " is busy, so Bilt sign-in can't receive its callback.", e);
        }
        callbackServer.createContext("/callback", this::handleCallback);
        callbackServer.start();
    }

    private void handleCallback(HttpExchange exchange) throws IOException {
        Map<String, String> query = new HashMap<>();
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw != null) {
            for (String pair : raw.split("&")) {
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    query.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                            URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
                }
            }
        }
        boolean ok;
        synchronized (this) {
            String verifier = pending.remove(String.valueOf(query.get("state")));
            String code = query.get("code");
            ok = verifier != null && code != null && exchange("grant_type=authorization_code"
                    + "&client_id=" + enc(clientId) + "&code=" + enc(code)
                    + "&redirect_uri=" + enc(redirectUri) + "&code_verifier=" + enc(verifier));
        }
        exchange.getResponseHeaders().add("Location", returnUrl + (ok ? "?bilt=connected" : "?bilt=failed"));
        exchange.sendResponseHeaders(302, -1);
        try (OutputStream ignored = exchange.getResponseBody()) {
            // empty body
        }
    }

    private boolean exchange(String form) {
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(tokenUrl)
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                LOG.warn("Bilt token endpoint returned HTTP {}", response.statusCode());
                return false;
            }
            JsonNode json = JSON.readTree(response.body());
            accessToken = json.required("access_token").asString();
            refreshToken = json.path("refresh_token").asString(refreshToken);
            long lifetime = json.path("expires_in").asLong(900);
            refreshAt = Instant.now().plus(lifetime >= 900 ? REFRESH_AFTER : Duration.ofSeconds(lifetime * 13 / 15));
            generation++;
            return true;
        } catch (IOException e) {
            LOG.warn("Could not reach the Bilt token endpoint");
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static String challenge(String verifier) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String randomToken(int bytes) {
        byte[] buffer = new byte[bytes];
        RANDOM.nextBytes(buffer);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buffer);
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}

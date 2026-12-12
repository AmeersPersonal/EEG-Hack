package backend.auth;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.annotation.PreDestroy;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * ============================================================================
 * @file: AuthController
 * @module: auth
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   OAuth 2.0 authorization-code + PKCE (S256) sign-in. Runs a loopback-only callback listener
 *   on port 45454 (the redirect URI Bilt registered) only while a sign-in is pending.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   "Sign in with Bilt": the member approves on Bilt's own page; we never see their password.
 * ============================================================================
 */
@RestController
public class AuthController {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final TokenManager tokens;
    private final URI authorizationEndpoint;
    private final String clientId;
    private final String scope;
    private final int callbackPort;

    private HttpServer callbackServer;
    private String pendingState;
    private String pendingVerifier;

    /**
     * ============================================================================
     * @function: AuthController
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Constructor injection of OIDC settings.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    AuthController(TokenManager tokens,
                   @Value("${bilt.oidc.authorization-endpoint}") URI authorizationEndpoint,
                   @Value("${bilt.oidc.client-id}") String clientId,
                   @Value("${bilt.oidc.scope}") String scope,
                   @Value("${bilt.oidc.callback-port}") int callbackPort) {
        this.tokens = tokens;
        this.authorizationEndpoint = authorizationEndpoint;
        this.clientId = clientId;
        this.scope = scope;
        this.callbackPort = callbackPort;
    }

    /**
     * ============================================================================
     * @function: login
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /auth/login. Creates state and verifier, starts the listener, returns the Bilt URL.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Gives the member the link to sign in.
     * ============================================================================
     */
    @GetMapping("/auth/login")
    synchronized Map<String, String> login() {
        pendingState = randomUrlSafe();
        pendingVerifier = randomUrlSafe();
        startCallbackServer();
        String url = authorizationEndpoint + "?response_type=code"
                + "&client_id=" + encode(clientId)
                + "&redirect_uri=" + encode(redirectUri())
                + "&scope=" + encode(scope)
                + "&state=" + pendingState
                + "&code_challenge=" + challenge(pendingVerifier)
                + "&code_challenge_method=S256";
        return Map.of("authorizationUrl", url);
    }

    /**
     * ============================================================================
     * @function: status
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /auth/status. Returns only a boolean, never token material.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Lets the app show whether the member is signed in.
     * ============================================================================
     */
    @GetMapping("/auth/status")
    Map<String, Boolean> status() {
        return Map.of("signedIn", tokens.signedIn());
    }

    /**
     * ============================================================================
     * @function: logout
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /auth/logout. Clears in-memory tokens (does not revoke them at Bilt).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Signs the member out of the concierge.
     * ============================================================================
     */
    @PostMapping("/auth/logout")
    Map<String, Boolean> logout() {
        tokens.signOut();
        return Map.of("signedIn", false);
    }

    /**
     * ============================================================================
     * @function: challenge
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   BASE64URL(SHA-256(verifier)) per RFC 7636.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Stops a stolen sign-in code from being usable.
     * ============================================================================
     */
    static String challenge(String verifier) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * ============================================================================
     * @function: randomUrlSafe
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   32 random bytes, base64url (43 chars).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Unguessable one-time values for sign-in.
     * ============================================================================
     */
    private static String randomUrlSafe() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * ============================================================================
     * @function: encode
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   UTF-8 URL encoding.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Formatting only.
     * ============================================================================
     */
    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /**
     * ============================================================================
     * @function: redirectUri
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The exact loopback redirect URI registered for hackathon-connector.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Where Bilt sends the member back.
     * ============================================================================
     */
    private String redirectUri() {
        return "http://127.0.0.1:" + callbackPort + "/callback";
    }

    /**
     * ============================================================================
     * @function: startCallbackServer
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Binds 127.0.0.1 if not already listening. 500 if the port is taken.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Waits for the member to finish signing in.
     * ============================================================================
     */
    private void startCallbackServer() {
        if (callbackServer != null) {
            return;
        }
        try {
            InetAddress loopback = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
            callbackServer = HttpServer.create(new InetSocketAddress(loopback, callbackPort), 0);
            callbackServer.createContext("/callback", this::handleCallback);
            callbackServer.start();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Could not listen on port " + callbackPort + " for the sign-in callback.", e);
        }
    }

    /**
     * ============================================================================
     * @function: handleCallback
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Verifies state, exchanges the code, replies with plain text, then stops the listener.
     *   A wrong state is rejected and the pending sign-in stays open.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Confirms to the member that sign-in worked.
     * ============================================================================
     */
    private synchronized void handleCallback(HttpExchange exchange) throws IOException {
        Map<String, String> query = new HashMap<>();
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw != null) {
            for (String pair : raw.split("&")) {
                String[] parts = pair.split("=", 2);
                query.put(parts[0], parts.length > 1 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "");
            }
        }
        int status = 400;
        String message = "Sign-in failed. Start again at /auth/login.";
        boolean done = false;
        if (pendingState != null && pendingState.equals(query.get("state"))) {
            done = true;
            if (query.containsKey("code")) {
                try {
                    tokens.exchangeCode(query.get("code"), pendingVerifier, redirectUri());
                    status = 200;
                    message = "Signed in to Bilt. You can close this tab.";
                } catch (ResponseStatusException e) {
                    message = String.valueOf(e.getReason());
                }
            }
            pendingState = null;
            pendingVerifier = null;
        }
        byte[] body = message.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
        if (done) {
            stopCallbackServer();
        }
    }

    /**
     * ============================================================================
     * @function: stopCallbackServer
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Closes the listener; also runs at shutdown.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Closes the sign-in door once it is no longer needed.
     * ============================================================================
     */
    @PreDestroy
    synchronized void stopCallbackServer() {
        if (callbackServer != null) {
            callbackServer.stop(0);
            callbackServer = null;
        }
    }
}

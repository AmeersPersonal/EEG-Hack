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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.annotation.PreDestroy;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * ============================================================================
 * @file: AuthController
 * @module: auth
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   OAuth 2.0 authorization-code + PKCE (S256) sign-in. Runs a loopback-only callback listener
 *   on port 45454 (the redirect URI Bilt registered) only while a sign-in is pending. At most one
 *   sign-in is pending; it ends on the matching callback, on sign-out, or 10 minutes after it began.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   "Sign in with Bilt": the member approves on Bilt's own page; we never see their password.
 * ============================================================================
 */
@RestController
public class AuthController {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration PENDING_LIFETIME = Duration.ofMinutes(10);

    private final TokenManager tokens;
    private final URI authorizationEndpoint;
    private final String clientId;
    private final String scope;
    private final int callbackPort;
    private final Clock clock;

    private HttpServer callbackServer;
    private String pendingState;
    private String pendingVerifier;
    private Instant pendingUntil;

    /**
     * ============================================================================
     * @function: AuthController (Spring)
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Constructor injection of OIDC settings, with the system clock.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    @Value("${app.public-demo:false}")
    private boolean publicDemo;

    @Value("${app.demo.passcode:}")
    private String demoPasscode = "";

    @Autowired
    AuthController(TokenManager tokens,
                   @Value("${bilt.oidc.authorization-endpoint}") URI authorizationEndpoint,
                   @Value("${bilt.oidc.client-id}") String clientId,
                   @Value("${bilt.oidc.scope}") String scope,
                   @Value("${bilt.oidc.callback-port}") int callbackPort) {
        this(tokens, authorizationEndpoint, clientId, scope, callbackPort, Clock.systemUTC());
    }

    /**
     * ============================================================================
     * @function: AuthController (testable)
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Same, with an explicit clock.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Lets tests prove that an abandoned sign-in expires.
     * ============================================================================
     */
    AuthController(TokenManager tokens, URI authorizationEndpoint, String clientId, String scope,
                   int callbackPort, Clock clock) {
        this.tokens = tokens;
        this.authorizationEndpoint = authorizationEndpoint;
        this.clientId = clientId;
        this.scope = scope;
        this.callbackPort = callbackPort;
        this.clock = clock;
    }

    /**
     * ============================================================================
     * @function: login
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /auth/login. Starts the listener and returns the Bilt URL. While a sign-in is pending
     *   the URL is the same on every call, so a repeat call (or another website's GET) cannot break
     *   an open Bilt tab; otherwise creates a new state and verifier. Repeats do not extend the
     *   10-minute lifetime.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Gives the member the link to sign in.
     * ============================================================================
     */
    @GetMapping("/auth/login")
    synchronized Map<String, String> login() {
        startCallbackServer();
        if (!pending()) {
            pendingState = randomUrlSafe();
            pendingVerifier = randomUrlSafe();
            pendingUntil = clock.instant().plus(PENDING_LIFETIME);
        }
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
        // presenter: the hosted demo takes a pasted callback address instead of the loopback listener
        return Map.of("signedIn", tokens.signedIn(), "presenter", publicDemo && demoPasscode.length() >= 20);
    }

    /**
     * ============================================================================
     * @function: complete
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /auth/complete {"url"}. For a hosted server, which Bilt cannot redirect to: takes the
     *   address the browser landed on, checks its state against the pending sign-in and exchanges
     *   the code with PKCE. 400 if it does not match; 401/502 from the token exchange.
     *   LocalOnlyFilter requires the presenter passcode in the public demo.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The presenter connects the demo account by pasting one address.
     * ============================================================================
     */
    @PostMapping("/auth/complete")
    synchronized Map<String, Boolean> complete(@RequestBody Map<String, String> body) {
        String url = String.valueOf(body.get("url")).strip();
        Map<String, String> query;
        try {
            query = parseQuery(url.substring(url.indexOf('?') + 1));
        } catch (IllegalArgumentException badEncoding) {
            query = Map.of();
        }
        if (!pending() || !pendingState.equals(query.get("state")) || !query.containsKey("code")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "That address does not match this sign-in. Open Bilt sign-in again.");
        }
        String verifier = pendingVerifier;
        stopCallbackServer();
        tokens.exchangeCode(query.get("code"), verifier, redirectUri());
        return Map.of("signedIn", true);
    }

    /**
     * ============================================================================
     * @function: parseQuery
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Splits and decodes a raw query string; null gives an empty map.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Reads what Bilt sent back.
     * ============================================================================
     */
    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> query = new HashMap<>();
        if (raw != null) {
            for (String pair : raw.split("&")) {
                String[] parts = pair.split("=", 2);
                query.put(parts[0], parts.length > 1 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "");
            }
        }
        return query;
    }

    /**
     * ============================================================================
     * @function: logout
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /auth/logout. Cancels any pending sign-in, so an open Bilt tab cannot sign back in,
     *   then clears in-memory tokens (does not revoke them at Bilt). Waits for a code exchange
     *   already running, and signs that out too.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Signs the member out of the concierge.
     * ============================================================================
     */
    @PostMapping("/auth/logout")
    synchronized Map<String, Boolean> logout() {
        stopCallbackServer();
        tokens.signOut();
        return Map.of("signedIn", false);
    }

    /**
     * ============================================================================
     * @function: pending
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   True while a sign-in has been started, not finished or cancelled, and is within its
     *   lifetime. Callers hold this object's lock.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Is a sign-in still waiting for the member? A forgotten one stops counting.
     * ============================================================================
     */
    private boolean pending() {
        return pendingState != null && clock.instant().isBefore(pendingUntil);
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
     *   Binds 127.0.0.1 if not already listening. 500 if the port is taken. Requests run on their
     *   own threads: stop() waits for the dispatcher thread, so a callback waiting for this object's
     *   lock on that thread would deadlock a sign-out.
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
            callbackServer.setExecutor(task -> new Thread(task, "sign-in-callback").start());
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
     *   A matching state ends the pending sign-in before the exchange, so it is used once even if
     *   the exchange fails. A wrong state is rejected and the pending sign-in stays open. An expired
     *   state is rejected.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Confirms to the member that sign-in worked.
     * ============================================================================
     */
    private synchronized void handleCallback(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        int status = 400;
        String message = "Sign-in failed. Start again at /auth/login.";
        boolean done = false;
        if (pending() && pendingState.equals(query.get("state"))) {
            done = true;
            String verifier = pendingVerifier;
            pendingState = null;
            pendingVerifier = null;
            if (query.containsKey("code")) {
                try {
                    tokens.exchangeCode(query.get("code"), verifier, redirectUri());
                    status = 200;
                    message = "Signed in to Bilt. You can close this tab.";
                } catch (ResponseStatusException e) {
                    message = String.valueOf(e.getReason());
                }
            }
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
     *   Forgets any pending sign-in and closes the listener; also runs at shutdown.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Closes the sign-in door once it is no longer needed.
     * ============================================================================
     */
    @PreDestroy
    synchronized void stopCallbackServer() {
        pendingState = null;
        pendingVerifier = null;
        if (callbackServer != null) {
            callbackServer.stop(0);
            callbackServer = null;
        }
    }
}

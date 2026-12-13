package backend.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * ============================================================================
 * @file: PendingSignInTest
 * @module: auth
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Lifetime of a pending sign-in in AuthController. The callback listener runs on a free
 *   loopback port and the token endpoint is a loopback stand-in; no real service is contacted.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that a second "Sign in" click, or another page asking for the link, does not break
 *   the sign-in the member already has open.
 * ============================================================================
 */
class PendingSignInTest {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private HttpServer stub;
    private int tokenStatus = 200;
    private String tokenBody = "{\"access_token\":\"a\",\"refresh_token\":\"r\",\"expires_in\":900}";
    private String tokenRequest;
    private volatile Instant now = Instant.parse("2026-12-12T12:00:00Z");
    private TokenManager tokens;
    private AuthController auth;
    private int callbackPort;

    /**
     * ============================================================================
     * @function: start
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Starts the stub token endpoint and builds a controller on a free callback port.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A stand-in for Bilt's sign-in service.
     * ============================================================================
     */
    @BeforeEach
    void start() throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/", exchange -> {
            tokenRequest = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] body = tokenBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(tokenStatus, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        stub.start();
        try (ServerSocket free = new ServerSocket(0)) {
            callbackPort = free.getLocalPort();
        }
        URI tokenEndpoint = URI.create("http://127.0.0.1:" + stub.getAddress().getPort() + "/token");
        tokens = new TokenManager(tokenEndpoint, "test-client", Clock.systemUTC());
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(call -> now);
        auth = new AuthController(tokens, URI.create("https://sign-in.test/auth"), "test-client",
                "scope", callbackPort, clock);
    }

    /**
     * ============================================================================
     * @function: stop
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Closes the callback listener and the stub.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Cleanup only.
     * ============================================================================
     */
    @AfterEach
    void stop() {
        auth.stopCallbackServer();
        stub.stop(0);
    }

    /**
     * ============================================================================
     * @function: aSecondLoginKeepsTheFirstSignInAlive
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Two login calls return one URL, and the first tab's callback signs in with the verifier
     *   that matches that URL's challenge.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Clicking "Sign in" twice still works.
     * ============================================================================
     */
    @Test
    void aSecondLoginKeepsTheFirstSignInAlive() throws Exception {
        String first = login();
        String second = login();

        HttpResponse<String> callback = callback(first, "code=c");

        assertEquals(200, callback.statusCode(), callback.body());
        assertEquals(first, second);
        assertTrue(tokens.signedIn());
        String verifier = tokenRequest.replaceAll(".*(?:^|&)code_verifier=([^&]*).*", "$1");
        assertEquals(param(first, "code_challenge"), AuthController.challenge(verifier));
    }

    /**
     * ============================================================================
     * @function: aFinishedOrFailedSignInGetsANewLink
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   After success, a declined consent, a token endpoint error, or an unreadable token reply,
     *   the next login returns a new URL. A wrong state leaves the pending one in place.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Once an attempt is over, the next one starts fresh.
     * ============================================================================
     */
    @Test
    void aFinishedOrFailedSignInGetsANewLink() throws Exception {
        String url = login();
        assertEquals(400, send("state=wrong&code=c").statusCode());
        assertEquals(url, login());

        assertEquals(200, callback(url, "code=c").statusCode());
        String afterSuccess = login();
        assertNotEquals(url, afterSuccess);

        assertEquals(400, callback(afterSuccess, "error=access_denied").statusCode());
        String afterDecline = login();
        assertNotEquals(afterSuccess, afterDecline);

        tokenStatus = 500;
        assertEquals(400, callback(afterDecline, "code=c").statusCode());
        String afterOutage = login();
        assertNotEquals(afterDecline, afterOutage);

        tokenStatus = 200;
        tokenBody = "<html>not json</html>";
        try {
            callback(afterOutage, "code=c");
        } catch (IOException e) {
            // The listener drops the connection on an unreadable reply.
        }
        assertNotEquals(afterOutage, login());
    }

    /**
     * ============================================================================
     * @function: signOutCancelsThePendingSignIn
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   After logout the old tab's callback cannot sign in (the listener is closed) and the next
     *   login returns a new URL on the same port.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A Bilt tab left open cannot sign the member back in after they signed out.
     * ============================================================================
     */
    @Test
    void signOutCancelsThePendingSignIn() throws Exception {
        String url = login();

        auth.logout();

        try {
            assertEquals(400, callback(url, "code=c").statusCode());
        } catch (IOException e) {
            // Nothing is listening any more.
        }
        assertFalse(tokens.signedIn());
        String next = login();
        assertNotEquals(url, next);
        assertEquals(200, callback(next, "code=c").statusCode());
    }

    /**
     * ============================================================================
     * @function: anAbandonedSignInAgesOut
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Just under 10 minutes the URL is unchanged, and repeat logins do not extend it. At 10
     *   minutes the old callback is rejected and the next login returns a new, working URL.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A sign-in link forgotten in a tab does not stay usable for ever.
     * ============================================================================
     */
    @Test
    void anAbandonedSignInAgesOut() throws Exception {
        Instant start = now;
        String url = login();
        now = start.plus(Duration.ofMinutes(10)).minusSeconds(1);
        assertEquals(url, login());

        now = start.plus(Duration.ofMinutes(10));

        assertEquals(400, callback(url, "code=c").statusCode());
        assertFalse(tokens.signedIn());
        String next = login();
        assertNotEquals(url, next);
        assertEquals(200, callback(next, "code=c").statusCode());
    }

    /**
     * ============================================================================
     * @function: signOutDoesNotHangWhileACallbackIsWaiting
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Holds the controller's lock until a callback is blocked on it, then signs out. Closing the
     *   listener must not wait for that blocked request, or both threads stop for good.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Signing out at the same moment Bilt sends the member back cannot freeze sign-in.
     * ============================================================================
     */
    @Test
    void signOutDoesNotHangWhileACallbackIsWaiting() {
        String url = login();

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            synchronized (auth) {
                http.sendAsync(request("state=" + param(url, "state") + "&code=c"),
                        HttpResponse.BodyHandlers.ofString());
                while (!callbackIsWaiting()) {
                    Thread.sleep(10);
                }
                auth.logout();
            }
        });

        assertFalse(tokens.signedIn());
    }

    /**
     * ============================================================================
     * @function: callbackIsWaiting
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   True once some thread is blocked entering handleCallback.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Lines up the two actions for the test above.
     * ============================================================================
     */
    private static boolean callbackIsWaiting() {
        return Thread.getAllStackTraces().entrySet().stream()
                .anyMatch(thread -> thread.getKey().getState() == Thread.State.BLOCKED
                        && Arrays.stream(thread.getValue())
                                .anyMatch(frame -> frame.getMethodName().equals("handleCallback")));
    }

    /**
     * ============================================================================
     * @function: login
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The authorization URL from GET /auth/login.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The "Sign in" click.
     * ============================================================================
     */
    private String login() {
        return auth.login().get("authorizationUrl");
    }

    /**
     * ============================================================================
     * @function: param
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One query parameter of an authorization URL.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Reads the sign-in link.
     * ============================================================================
     */
    private static String param(String url, String name) {
        return UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst(name);
    }

    /**
     * ============================================================================
     * @function: callback
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Calls the loopback callback as Bilt would for the tab opened from the given URL.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The member finishing in one Bilt tab.
     * ============================================================================
     */
    private HttpResponse<String> callback(String url, String result) throws Exception {
        return send("state=" + param(url, "state") + "&" + result);
    }

    /**
     * ============================================================================
     * @function: send
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /callback with the given query string.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The browser coming back from Bilt.
     * ============================================================================
     */
    private HttpResponse<String> send(String query) throws Exception {
        return http.send(request(query), HttpResponse.BodyHandlers.ofString());
    }

    /**
     * ============================================================================
     * @function: request
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The callback request on this test's port.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Formatting only.
     * ============================================================================
     */
    private HttpRequest request(String query) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + callbackPort + "/callback?" + query))
                .timeout(Duration.ofSeconds(10))
                .build();
    }
}

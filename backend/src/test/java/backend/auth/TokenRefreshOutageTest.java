package backend.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * ============================================================================
 * @file: TokenRefreshOutageTest
 * @module: auth
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   TokenManager when the token endpoint fails near expiry, against a loopback stand-in and a
 *   hand-moved clock. No real service is contacted.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that a short Bilt sign-in outage does not interrupt a member who is still signed in.
 * ============================================================================
 */
class TokenRefreshOutageTest {

    private static final int DROP_CONNECTION = 0;

    private volatile Instant now = Instant.parse("2026-12-12T12:00:00Z");
    private volatile int answer = 200;
    private volatile Duration answerTakes = Duration.ZERO;
    private volatile int requests;

    private HttpServer stub;
    private TokenManager tokens;

    /**
     * ============================================================================
     * @function: signInWithSixtySecondToken
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Starts the stand-in and signs in with expires_in 60, already inside the refresh margin.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Test setup: a member whose pass is about to be renewed.
     * ============================================================================
     */
    @BeforeEach
    void signInWithSixtySecondToken() throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/token", this::handle);
        stub.start();
        tokens = new TokenManager(URI.create("http://127.0.0.1:" + stub.getAddress().getPort() + "/token"),
                "test-client", clock());
        tokens.exchangeCode("code", "verifier", "http://127.0.0.1/callback");
    }

    /**
     * ============================================================================
     * @function: stopStub
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Stops the stand-in.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Test cleanup.
     * ============================================================================
     */
    @AfterEach
    void stopStub() {
        stub.stop(0);
    }

    /**
     * ============================================================================
     * @function: transientFailureKeepsTheValidToken
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A 5xx answer or a dropped connection returns the current, unexpired token.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A hiccup at Bilt sign-in does not break the member's request.
     * ============================================================================
     */
    @ParameterizedTest
    @ValueSource(ints = {500, 502, 503, DROP_CONNECTION})
    void transientFailureKeepsTheValidToken(int failure) {
        answer = failure;

        assertEquals("token-1", tokens.accessToken());
        assertTrue(tokens.signedIn());
    }

    /**
     * ============================================================================
     * @function: pausesBetweenRefreshAttempts
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   After a failure no new request is sent for 30s; then one is, and recovery yields a new token.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   During an outage the member does not wait on Bilt sign-in for every request.
     * ============================================================================
     */
    @Test
    void pausesBetweenRefreshAttempts() {
        answer = 500;

        tokens.accessToken();
        now = now.plusSeconds(29);
        assertEquals("token-1", tokens.accessToken());
        assertEquals(2, requests, "sign-in plus one refresh attempt");

        now = now.plusSeconds(1);
        assertEquals("token-1", tokens.accessToken());
        assertEquals(3, requests);

        answer = 200;
        now = now.plusSeconds(30);
        assertEquals("token-4", tokens.accessToken());
    }

    /**
     * ============================================================================
     * @function: expiredTokenStillFails
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   From the expiry instant every call tries to refresh and gets 502, even inside the pause.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   An expired pass is never used, and the member stays signed in for when Bilt is back.
     * ============================================================================
     */
    @Test
    void expiredTokenStillFails() {
        answer = 500;
        now = now.plusSeconds(50);
        assertEquals("token-1", tokens.accessToken());

        now = now.plusSeconds(10);
        for (int call = 0; call < 2; call++) {
            ResponseStatusException e = assertThrows(ResponseStatusException.class, tokens::accessToken);
            assertEquals(HttpStatus.BAD_GATEWAY, e.getStatusCode());
        }
        assertEquals(4, requests);
        assertTrue(tokens.signedIn());
    }

    /**
     * ============================================================================
     * @function: tokenThatExpiresDuringTheAttemptIsNotReturned
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Expiry is judged after the slow failed request, not before it.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pass that runs out while Bilt is slow is not used.
     * ============================================================================
     */
    @Test
    void tokenThatExpiresDuringTheAttemptIsNotReturned() {
        answer = 500;
        answerTakes = Duration.ofSeconds(20);
        now = now.plusSeconds(50);

        ResponseStatusException e = assertThrows(ResponseStatusException.class, tokens::accessToken);
        assertEquals(HttpStatus.BAD_GATEWAY, e.getStatusCode());
    }

    /**
     * ============================================================================
     * @function: rejectionStillSignsOut
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A 4xx refresh answer gives 401 and discards the tokens, although not yet expired.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   If Bilt says no, the member is signed out.
     * ============================================================================
     */
    @Test
    void rejectionStillSignsOut() {
        answer = 400;

        ResponseStatusException e = assertThrows(ResponseStatusException.class, tokens::accessToken);
        assertEquals(HttpStatus.UNAUTHORIZED, e.getStatusCode());
        assertFalse(tokens.signedIn());
    }

    /**
     * ============================================================================
     * @function: handle
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Counts the request, moves the clock by answerTakes, then drops the connection or answers
     *   with the chosen status. A 200 issues token-N with expires_in 60.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Stand-in for Bilt's sign-in service.
     * ============================================================================
     */
    private void handle(HttpExchange exchange) throws IOException {
        int number = ++requests;
        exchange.getRequestBody().readAllBytes();
        now = now.plus(answerTakes);
        if (answer != DROP_CONNECTION) {
            byte[] body = ("{\"access_token\":\"token-" + number + "\",\"refresh_token\":\"r\",\"expires_in\":60}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(answer, body.length);
            exchange.getResponseBody().write(body);
        }
        exchange.close();
    }

    /**
     * ============================================================================
     * @function: clock
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Clock that reads the test's {@code now} field.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Lets the test move time without waiting.
     * ============================================================================
     */
    private Clock clock() {
        return new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now;
            }
        };
    }
}

package backend.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * ============================================================================
 * @file: PublicDemoFilterTest
 * @module: auth
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   The public-demo allowlist of LocalOnlyFilter.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that visitors to the hosted demo reach only the pages meant for them.
 * ============================================================================
 */
class PublicDemoFilterTest {

    /**
     * ============================================================================
     * @function: servesTheDemoAndNothingElse
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Allowed paths forward; account paths are 403.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Visitors see the demo only.
     * ============================================================================
     */
    @Test
    void servesTheDemoAndNothingElse() throws Exception {
        LocalOnlyFilter filter = new LocalOnlyFilter();
        ReflectionTestUtils.setField(filter, "publicDemo", true);

        assertEquals("/events", send(filter, "GET", "/api/events").getForwardedUrl());
        assertEquals("/turns", send(filter, "POST", "/api/turns").getForwardedUrl());
        assertEquals("/checkout/sessions", send(filter, "POST", "/api/checkout/sessions").getForwardedUrl());
        assertEquals("/chat/stream", send(filter, "POST", "/api/chat/stream").getForwardedUrl());
        assertEquals(200, send(filter, "GET", "/assets/index-a1.js").getStatus());
        for (String path : new String[] {"/api/auth/login", "/api/mcp/tools", "/api/demo/fans/1/points", "/auth/login",
                "/mcp/tools", "/events"}) {
            assertEquals(403, send(filter, "GET", path).getStatus(), path);
        }
        for (String path : new String[] {"/sports/games", "/demo/members/BLT-1003/fan", "/demo/fans/1",
                "/demo/fans/1/games"}) {
            assertEquals(path, send(filter, "GET", "/api" + path).getForwardedUrl());
        }
        for (String path : new String[] {"/travel/flights", "/travel/events/MOCK-HEAT-1/plan",
                "/gameday/1/plan", "/demo/fans/1/checkins"}) {
            assertEquals(path, send(filter, "POST", "/api" + path).getForwardedUrl());
        }
        for (String path : new String[] {"/api/auth/logout", "/api/demo/links", "/api/sports/refresh",
                "/travel/flights"}) {
            assertEquals(403, send(filter, "POST", path).getStatus(), path);
        }
    }

    /**
     * ============================================================================
     * @function: sharingNeedsThePasscodeAndKeepsTheAllowlist
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Share mode: 401 without the passcode, allowlist with it, foreign writes 403, a
     *   forwarded request with a rewritten Host is still challenged.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Only invited people get in, and they cannot sign the member out.
     * ============================================================================
     */
    @Test
    void sharingNeedsThePasscodeAndKeepsTheAllowlist() throws Exception {
        LocalOnlyFilter filter = new LocalOnlyFilter();
        ReflectionTestUtils.setField(filter, "sharePasscode", "correct-horse-battery-staple");
        String good = basic("correct-horse-battery-staple");

        assertEquals(401, shared(filter, "GET", "/api/events", null, null).getStatus());
        assertEquals(401, shared(filter, "GET", "/api/events", basic("wrong-passcode"), null).getStatus());
        assertEquals("/events", shared(filter, "GET", "/api/events", good, null).getForwardedUrl());
        assertEquals("/chat/stream",
                shared(filter, "POST", "/api/chat/stream", good, "https://demo.ngrok.app").getForwardedUrl());
        assertEquals(200, shared(filter, "GET", "/pigeon.glb", good, null).getStatus());
        assertEquals(403, shared(filter, "POST", "/api/chat", good, "https://evil.example").getStatus());
        assertEquals(403, shared(filter, "POST", "/api/auth/logout", good, null).getStatus());
        assertEquals(403, shared(filter, "GET", "/api/auth/login", good, null).getStatus());
        assertEquals(403, shared(filter, "GET", "/mcp/tools", good, null).getStatus());
        assertEquals("/sports/games", shared(filter, "GET", "/api/sports/games", good, null).getForwardedUrl());
        assertEquals("/travel/flights", shared(filter, "POST", "/api/travel/flights", good, null).getForwardedUrl());

        MockHttpServletRequest rewritten = new MockHttpServletRequest("GET", "/auth/login");
        rewritten.setServerName("localhost");
        rewritten.addHeader("X-Forwarded-For", "203.0.113.7");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(rewritten, response, new MockFilterChain());
        assertEquals(401, response.getStatus());
    }

    /**
     * ============================================================================
     * @function: guessingFloodingAndLateRequestsAreRefused
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Lockout after 10 wrong passcodes, per client; 20 writes a minute; expiry; https-only Origin.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The invitation cannot be guessed, abused or used after the demo.
     * ============================================================================
     */
    @Test
    void guessingFloodingAndLateRequestsAreRefused() throws Exception {
        LocalOnlyFilter filter = new LocalOnlyFilter();
        ReflectionTestUtils.setField(filter, "sharePasscode", "correct-horse-battery-staple");
        String good = basic("correct-horse-battery-staple");

        assertEquals(403, shared(filter, "POST", "/api/turns", good, "http://demo.ngrok.app").getStatus());
        for (int i = 0; i < 20; i++) {
            assertEquals("/turns", shared(filter, "POST", "/api/turns", good, null).getForwardedUrl());
        }
        assertEquals(429, shared(filter, "POST", "/api/turns", good, null).getStatus());

        for (int i = 0; i < 10; i++) {
            assertEquals(401, shared(filter, "GET", "/api/events", basic("guess-" + i), null).getStatus());
        }
        assertEquals(429, shared(filter, "GET", "/api/events", good, null).getStatus());

        ReflectionTestUtils.setField(filter, "clock",
                Clock.offset(Clock.systemUTC(), Duration.ofMinutes(121)));
        assertEquals(403, shared(filter, "GET", "/api/events", good, null).getStatus());
    }

    /**
     * ============================================================================
     * @function: basic
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Builds a Basic Authorization header.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Test helper.
     * ============================================================================
     */
    /**
     * ============================================================================
     * @function: onlyThePresenterCanSignIn
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   With a presenter passcode, the three sign-in routes need it; share mode never gets them.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Visitors cannot connect or disconnect the demo account.
     * ============================================================================
     */
    @Test
    void onlyThePresenterCanSignIn() throws Exception {
        LocalOnlyFilter filter = new LocalOnlyFilter();
        ReflectionTestUtils.setField(filter, "publicDemo", true);
        ReflectionTestUtils.setField(filter, "demoPasscode", "presenter-passcode-123456");

        assertEquals(401, send(filter, "GET", "/api/auth/login").getStatus());
        assertEquals(401, send(filter, "POST", "/api/auth/logout").getStatus());
        for (String[] route : new String[][] {{"GET", "/auth/login"}, {"POST", "/auth/complete"},
                {"POST", "/auth/logout"}}) {
            MockHttpServletRequest request = new MockHttpServletRequest(route[0], "/api" + route[1]);
            request.setServletPath("/api" + route[1]);
            request.addHeader("X-Demo-Passcode", "presenter-passcode-123456");
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(request, response, new MockFilterChain());
            assertEquals(route[1], response.getForwardedUrl());
        }
        assertEquals(403, send(filter, "GET", "/api/mcp/tools").getStatus());

        ReflectionTestUtils.setField(filter, "publicDemo", false);
        ReflectionTestUtils.setField(filter, "sharePasscode", "correct-horse-battery-staple");
        assertEquals(403, shared(filter, "GET", "/api/auth/login", basic("correct-horse-battery-staple"), null)
                .getStatus());
    }

    private static String basic(String passcode) {
        return "Basic " + Base64.getEncoder().encodeToString(("guest:" + passcode).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * ============================================================================
     * @function: shared
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Runs one tunneled request through the filter.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Test helper.
     * ============================================================================
     */
    private static MockHttpServletResponse shared(LocalOnlyFilter filter, String method, String path,
            String authorization, String origin) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setServletPath(path);
        request.setServerName("demo.ngrok.app");
        request.addHeader("Host", "demo.ngrok.app");
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        if (origin != null) {
            request.addHeader("Origin", origin);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    /**
     * ============================================================================
     * @function: send
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Runs one request through the filter.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Test helper.
     * ============================================================================
     */
    private static MockHttpServletResponse send(LocalOnlyFilter filter, String method, String path)
            throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setServletPath(path);
        request.setServerName("demo.vercel.app");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }
}

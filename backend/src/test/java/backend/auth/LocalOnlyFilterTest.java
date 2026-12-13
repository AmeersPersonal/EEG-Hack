package backend.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;

import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.ServletException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * ============================================================================
 * @file: LocalOnlyFilterTest
 * @module: auth
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Origin and Host rules of LocalOnlyFilter, plus the cross-site sign-out case against the real
 *   AuthController. Tokens come from a loopback stand-in; no real service is contacted.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that another website cannot sign the member out or change anything on their behalf.
 * ============================================================================
 */
class LocalOnlyFilterTest {

    /**
     * ============================================================================
     * @function: crossSiteLogoutKeepsTheSession
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A text/plain POST /auth/logout from a foreign Origin gets 403 and tokens stay; the dev
     *   frontend's logout (loopback Origin, no custom header) still signs out.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A website the member visits cannot sign them out, while the app's own button works.
     * ============================================================================
     */
    @Test
    void crossSiteLogoutKeepsTheSession() throws Exception {
        HttpServer stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/", exchange -> {
            byte[] body = "{\"access_token\":\"a\",\"refresh_token\":\"r\",\"expires_in\":900}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        stub.start();
        try {
            URI url = URI.create("http://127.0.0.1:" + stub.getAddress().getPort() + "/token");
            TokenManager tokens = new TokenManager(url, "test-client", Clock.systemUTC());
            tokens.exchangeCode("code", "verifier", "http://127.0.0.1/callback");
            MockMvc mvc = MockMvcBuilders
                    .standaloneSetup(new AuthController(tokens, url, "test-client", "scope", 0))
                    .addFilters(new LocalOnlyFilter())
                    .build();

            int foreign = mvc.perform(post("/auth/logout").header("Origin", "https://evil.example")
                    .contentType("text/plain")).andReturn().getResponse().getStatus();

            assertEquals(403, foreign);
            assertTrue(tokens.signedIn());

            int local = mvc.perform(post("/auth/logout").header("Origin", "http://localhost:5173"))
                    .andReturn().getResponse().getStatus();

            assertEquals(200, local);
            assertEquals(false, tokens.signedIn());
        } finally {
            stub.stop(0);
        }
    }

    /**
     * ============================================================================
     * @function: refusesWritesFromOtherOrigins
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Foreign, opaque, malformed and look-alike Origins get 403 on a POST.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Websites dressed up to look like this computer are still refused.
     * ============================================================================
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "https://evil.example", "null", "", "http://localhost.evil.example", "http://127.0.0.1.nip.io",
            "http://evil.example@localhost", "http://localhost@evil.example", "http://localhost:5173@evil.example",
            "http://localhost:5173.evil.example", "http://evil-localhost", "http://evil.example/http://localhost",
            "http://localhost https://evil.example", "http://localhost/", "http://localhost:", "localhost",
            "ws://localhost", "file://", "http://127.0.0.2", "http://127x0x0x1", "http://[::2]", "http://0.0.0.0"})
    void refusesWritesFromOtherOrigins(String origin) throws Exception {
        assertEquals(403, status("POST", "/auth/logout", "127.0.0.1", origin));
    }

    /**
     * ============================================================================
     * @function: allowsWritesFromThisComputer
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Loopback Origins (any port, http or https) pass.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The concierge app running on this computer keeps working.
     * ============================================================================
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "http://localhost:5173", "http://127.0.0.1:5173", "http://localhost", "https://localhost:8443",
            "http://127.0.0.1:8080", "http://[::1]:5173", "https://[::1]"})
    void allowsWritesFromThisComputer(String origin) throws Exception {
        assertEquals(200, status("POST", "/auth/logout", "127.0.0.1", origin));
    }

    /**
     * ============================================================================
     * @function: checksTheOriginOfEveryWriteMethod
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST, PUT, PATCH and DELETE are checked; GET, HEAD and OPTIONS are not.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Every kind of change is protected.
     * ============================================================================
     */
    @Test
    void checksTheOriginOfEveryWriteMethod() throws Exception {
        for (String method : new String[] {"POST", "PUT", "PATCH", "DELETE"}) {
            assertEquals(403, status(method, "/chat", "localhost", "https://evil.example"), method);
        }
        for (String method : new String[] {"GET", "HEAD", "OPTIONS"}) {
            assertEquals(200, status(method, "/health", "localhost", "https://evil.example"), method);
        }
    }

    /**
     * ============================================================================
     * @function: keepsTheExistingRules
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   No Origin passes, a foreign Host is refused, the webhook path is exempt from both checks.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Scripts on this computer and Bilt's payment notices still get through.
     * ============================================================================
     */
    @Test
    void keepsTheExistingRules() throws Exception {
        assertEquals(200, status("POST", "/auth/logout", "127.0.0.1", null));
        assertEquals(403, status("GET", "/health", "tunnel.example", null));
        assertEquals(403, status("POST", "/auth/logout", "tunnel.example", "http://localhost:5173"));
        assertEquals(200, status("POST", "/webhooks/bilt", "tunnel.example", "https://evil.example"));
        assertEquals(403, status("POST", "/webhooks/bilt/", "tunnel.example", null));
    }

    /**
     * ============================================================================
     * @function: forwardsApiForLocalRequests
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A local /api/x is forwarded to /x; a foreign-Origin write or foreign Host gets 403.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The app opened on this computer reaches its backend, and outsiders still cannot.
     * ============================================================================
     */
    @Test
    void forwardsApiForLocalRequests() throws Exception {
        MockHttpServletResponse read = api("GET", "localhost", null);
        assertEquals("/auth/status", read.getForwardedUrl());
        assertEquals("/auth/status", api("POST", "localhost", "http://localhost:8080").getForwardedUrl());
        assertEquals(403, api("POST", "localhost", "https://evil.example").getStatus());
        assertEquals(403, api("GET", "tunnel.example", null).getStatus());
    }

    /**
     * ============================================================================
     * @function: api
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Runs one /api/auth/status request through the filter and returns the response.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Test helper.
     * ============================================================================
     */
    private static MockHttpServletResponse api(String method, String host, String origin)
            throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/api/auth/status");
        request.setServletPath("/api/auth/status");
        request.addHeader("Host", host);
        if (origin != null) {
            request.addHeader("Origin", origin);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        new LocalOnlyFilter().doFilter(request, response, new MockFilterChain());
        return response;
    }

    /**
     * ============================================================================
     * @function: status
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Runs one request through the filter; 200 means it reached the chain.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Test helper.
     * ============================================================================
     */
    private static int status(String method, String uri, String host, String origin)
            throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.addHeader("Host", host);
        if (origin != null) {
            request.addHeader("Origin", origin);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        new LocalOnlyFilter().doFilter(request, response, chain);
        assertEquals(response.getStatus() == 200, chain.getRequest() != null);
        return response.getStatus();
    }
}

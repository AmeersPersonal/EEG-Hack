package backend.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
 *   Proof that the hosted demo cannot reach a Bilt account.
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
        assertEquals("/checkout/sessions", send(filter, "POST", "/api/checkout/sessions").getForwardedUrl());
        assertEquals("/chat/stream", send(filter, "POST", "/api/chat/stream").getForwardedUrl());
        assertEquals(200, send(filter, "GET", "/assets/index-a1.js").getStatus());
        for (String path : new String[] {"/api/auth/login", "/api/mcp/tools", "/api/demo/fans/1", "/auth/login",
                "/mcp/tools", "/events"}) {
            assertEquals(403, send(filter, "GET", path).getStatus(), path);
        }
        for (String path : new String[] {"/api/auth/logout", "/api/travel/flights", "/travel/flights"}) {
            assertEquals(403, send(filter, "POST", path).getStatus(), path);
        }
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

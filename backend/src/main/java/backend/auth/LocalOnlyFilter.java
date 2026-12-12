package backend.auth;

import java.io.IOException;
import java.util.Set;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * ============================================================================
 * @file: LocalOnlyFilter
 * @module: auth
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Rejects any request whose Host is not loopback, except the signed webhook path. Protects the
 *   member session when a public tunnel forwards webhooks, and against DNS rebinding.
 *   A tunnel configured to rewrite Host to localhost would defeat this.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Only this computer can use a member's signed-in session.
 * ============================================================================
 */
@Component
public class LocalOnlyFilter extends OncePerRequestFilter {

    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");
    private static final String WEBHOOK_PATH = "/webhooks/bilt";

    /**
     * ============================================================================
     * @function: doFilterInternal
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   403 for a non-local Host unless the URI is exactly the webhook path.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Blocks outsiders.
     * ============================================================================
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (LOCAL_HOSTS.contains(request.getServerName()) || WEBHOOK_PATH.equals(request.getRequestURI())) {
            chain.doFilter(request, response);
        } else {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
        }
    }
}

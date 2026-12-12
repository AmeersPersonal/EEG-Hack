package backend.auth;

import java.io.IOException;
import java.util.Set;
import java.util.regex.Pattern;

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
 *   Rejects any request whose Host is not loopback, and any request other than GET/HEAD/OPTIONS
 *   that carries a non-loopback Origin, except on the signed webhook path. Protects the member
 *   session when a public tunnel forwards webhooks, against DNS rebinding and against cross-site
 *   writes. A request with no Origin (curl, server-to-server) passes the Origin check.
 *   A tunnel configured to rewrite Host to localhost would defeat the Host check.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Only this computer can use a member's signed-in session, and other websites the member visits
 *   cannot sign them out or change anything.
 * ============================================================================
 */
@Component
public class LocalOnlyFilter extends OncePerRequestFilter {

    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");
    private static final Set<String> READ_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    /** Must match the whole header, so look-alikes such as localhost.evil.example fail. */
    private static final Pattern LOCAL_ORIGIN =
            Pattern.compile("https?://(localhost|127\\.0\\.0\\.1|\\[::1])(:\\d{1,5})?");
    private static final String WEBHOOK_PATH = "/webhooks/bilt";

    /**
     * ============================================================================
     * @function: doFilterInternal
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   403 for a non-local Host, or a write whose Origin is present and not loopback ("null"
     *   included), unless the URI is exactly the webhook path.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Blocks outsiders, including other websites open in the member's browser.
     * ============================================================================
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String origin = request.getHeader("Origin");
        boolean foreignWrite = origin != null && !READ_METHODS.contains(request.getMethod())
                && !LOCAL_ORIGIN.matcher(origin).matches();
        if (WEBHOOK_PATH.equals(request.getRequestURI())
                || (LOCAL_HOSTS.contains(request.getServerName()) && !foreignWrite)) {
            chain.doFilter(request, response);
        } else {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
        }
    }
}

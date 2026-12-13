package backend.auth;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.regex.Pattern;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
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
 *   A local request for /api/x is forwarded to /x, so the built frontend works without Vite.
 *   app.public-demo=true (hosted container only, default false) replaces these rules with an
 *   allowlist: the built frontend plus demo endpoints under /api; everything else is 403.
 *   The public demo also forwards the Game day, games and Trips routes; share mode does not.
 *   app.share.passcode (SHARE_PASSCODE, 20+ characters, default off) lets a non-local request in
 *   through a tunnel: HTTP Basic auth with that passcode, then the same allowlist. A request is
 *   non-local if its Host is not loopback or it carries a tunnel's forwarding header. Sharing
 *   ends app.share.minutes after startup; wrong passcodes and writes are rate limited.
 *
 *   With app.demo.passcode (DEMO_PASSCODE, 20+ characters) the public demo also forwards the
 *   presenter's sign-in, completion and sign-out when X-Demo-Passcode matches, else 401.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Only this computer can use a member's signed-in session, and other websites the member visits
 *   cannot sign them out or change anything. The member may share the app with people who have
 *   the passcode; they can read the member's Bilt data through chat but cannot sign in or out.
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
    /** Public demo and share mode: no sign-in, MCP, travel or member data. */
    private static final Pattern PUBLIC_READS = Pattern.compile(
            "/(health|events|gaps|rewards|auth/status|checkout/sessions/[\\w-]+(/rewards)?)");
    private static final Pattern PUBLIC_WRITES = Pattern.compile(
            "/(chat(/stream)?|turns|suggestions|checkout/sessions(/[\\w-]+/simulate-payment)?)");
    /**
     * Public demo only, not share mode: the Game day, games and Trips pages. Travel and the game-day
     * plan spend the connected Bilt account's read-only tools; check-ins change the shared demo data.
     */
    private static final Pattern DEMO_PAGE_READS = Pattern.compile(
            "/(sports/games|demo/members/[\\w-]+/fan|demo/fans/[\\w-]+(/games)?)");
    private static final Pattern DEMO_PAGE_WRITES = Pattern.compile(
            "/(travel/flights|travel/events/[\\w-]+/plan|gameday/[\\w-]+/plan|demo/fans/[\\w-]+/checkins)");
    /** Public demo with a presenter passcode: only these need it, and only these can sign in or out. */
    private static final Pattern PRESENTER = Pattern.compile("GET /auth/login|POST /auth/(complete|logout)");
    private static final Pattern FRONTEND = Pattern.compile(
            "/|/index\\.html|/assets/[\\w.-]+|/outfits/[\\w-]+\\.jpg|/pigeon\\.glb|/pigeon-avatar\\.png");
    /** Set by ngrok and cloudflared, so a tunnel that rewrites Host is still seen as remote. */
    private static final String[] FORWARDING_HEADERS = {"X-Forwarded-For", "Cf-Connecting-Ip"};
    private static final int MIN_PASSCODE = 20;
    private static final int MAX_FAILURES = 10;
    private static final Duration LOCKOUT = Duration.ofMinutes(15);
    private static final int MAX_WRITES_PER_MINUTE = 20;

    @Value("${app.public-demo:false}")
    private boolean publicDemo;

    @Value("${app.share.passcode:}")
    private String sharePasscode = "";

    @Value("${app.demo.passcode:}")
    private String demoPasscode = "";

    @Value("${app.share.minutes:120}")
    private long shareMinutes = 120;

    private Clock clock = Clock.systemUTC();
    private final Instant started = Instant.now();
    /** Wrong passcodes per client address; guarded by this. */
    private final Map<String, Failures> failures = new HashMap<>();
    private long writeMinute;
    private int writes;

    private record Failures(int count, Instant since) {
    }

    /**
     * ============================================================================
     * @function: doFilterInternal
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   403 for a non-local request, or a write whose Origin is present and not loopback ("null"
     *   included), unless the URI is exactly the webhook path. With a share passcode set,
     *   non-local requests go to shared() instead. An allowed local /api/x is forwarded to /x.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Blocks outsiders, including other websites open in the member's browser.
     * ============================================================================
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (publicDemo) {
            publicDemo(request, response, chain);
            return;
        }
        boolean webhook = WEBHOOK_PATH.equals(request.getRequestURI());
        boolean local = LOCAL_HOSTS.contains(request.getServerName())
                && Stream.of(FORWARDING_HEADERS).allMatch(name -> request.getHeader(name) == null);
        if (!webhook && !local && sharePasscode.length() >= MIN_PASSCODE) {
            shared(request, response, chain);
            return;
        }
        String origin = request.getHeader("Origin");
        boolean foreignWrite = origin != null && !READ_METHODS.contains(request.getMethod())
                && !LOCAL_ORIGIN.matcher(origin).matches();
        if (!webhook && (!local || foreignWrite)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
        } else if (!webhook && request.getServletPath().startsWith("/api/")) {
            request.getRequestDispatcher(request.getServletPath().substring(4)).forward(request, response);
        } else {
            chain.doFilter(request, response);
        }
    }

    /**
     * ============================================================================
     * @function: shared
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   403 once sharing has expired; 429 for a locked-out client; 401 with a Basic challenge
     *   without the passcode (any user name, constant-time compare); 403 for a write whose Origin
     *   is not https on this Host; 429 past the write limit; then the publicDemo() allowlist.
     *   Adds no-sniff, no-frame, no-referrer and HSTS headers, and no-store outside static files.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Invited people type the passcode once and use the app; nobody else gets in.
     * ============================================================================
     */
    private void shared(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Strict-Transport-Security", "max-age=31536000");
        if (!FRONTEND.matcher(request.getServletPath()).matches()) {
            response.setHeader("Cache-Control", "no-store");
        }
        Instant now = clock.instant();
        if (now.isAfter(started.plus(Duration.ofMinutes(shareMinutes)))) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        String authorization = request.getHeader("Authorization");
        String client = client(request);
        if (lockedOut(client, now)) {
            response.sendError(429);
            return;
        }
        if (!hasPasscode(authorization)) {
            // A browser's first request has no header; only a wrong passcode counts.
            if (authorization != null) {
                failed(client, now);
            }
            response.setHeader("WWW-Authenticate", "Basic realm=\"Shared demo\", charset=\"UTF-8\"");
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        String origin = request.getHeader("Origin");
        String host = request.getHeader("Host");
        boolean write = !READ_METHODS.contains(request.getMethod());
        if (write && origin != null && !origin.equals("https://" + host)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        if (write && !takeWrite(now)) {
            response.sendError(429);
            return;
        }
        publicDemo(request, response, chain);
    }

    /**
     * ============================================================================
     * @function: hasPasscode
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   True if a Basic Authorization header's password equals the passcode.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Checks the invitation.
     * ============================================================================
     */
    private boolean hasPasscode(String header) {
        if (header == null || !header.startsWith("Basic ")) {
            return false;
        }
        try {
            String pair = new String(Base64.getDecoder().decode(header.substring(6)), StandardCharsets.UTF_8);
            int colon = pair.indexOf(':');
            return colon >= 0 && MessageDigest.isEqual(
                    pair.substring(colon + 1).getBytes(StandardCharsets.UTF_8),
                    sharePasscode.getBytes(StandardCharsets.UTF_8));
        } catch (IllegalArgumentException notBase64) {
            return false;
        }
    }

    /**
     * ============================================================================
     * @function: client
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Last X-Forwarded-For entry (the one the tunnel appended), else the socket address.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Tells visitors apart.
     * ============================================================================
     */
    private static String client(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        return forwarded == null ? String.valueOf(request.getRemoteAddr())
                : forwarded.substring(forwarded.lastIndexOf(',') + 1).strip();
    }

    /**
     * ============================================================================
     * @function: lockedOut
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   True after MAX_FAILURES wrong passcodes, until LOCKOUT since the first has passed.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Stops passcode guessing.
     * ============================================================================
     */
    private synchronized boolean lockedOut(String client, Instant now) {
        Failures seen = failures.get(client);
        if (seen != null && now.isAfter(seen.since().plus(LOCKOUT))) {
            failures.remove(client);
            return false;
        }
        return seen != null && seen.count() >= MAX_FAILURES;
    }

    /**
     * ============================================================================
     * @function: failed
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Counts a wrong passcode; the map is cleared if it passes 1000 clients.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Remembers bad guesses.
     * ============================================================================
     */
    private synchronized void failed(String client, Instant now) {
        if (failures.size() >= 1000) {
            failures.clear();
        }
        failures.merge(client, new Failures(1, now), (old, one) -> new Failures(old.count() + 1, old.since()));
    }

    /**
     * ============================================================================
     * @function: takeWrite
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   MAX_WRITES_PER_MINUTE across all visitors, per clock minute.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Visitors cannot run up the AI bill or use up Bilt lookups.
     * ============================================================================
     */
    private synchronized boolean takeWrite(Instant now) {
        long minute = now.getEpochSecond() / 60;
        if (minute != writeMinute) {
            writeMinute = minute;
            writes = 0;
        }
        return ++writes <= MAX_WRITES_PER_MINUTE;
    }

    /**
     * ============================================================================
     * @function: publicDemo
     * @module: auth
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Matches the decoded, normalized servlet path. Serves the frontend files and the webhook;
     *   forwards allowlisted /api/x to /x (the dev server does this rewrite locally); else 403.
     *   The DEMO_PAGE routes are forwarded only when publicDemo is set, so never in share mode.
     *   Presenter routes need X-Demo-Passcode; they are not rate limited, so that visitors
     *   guessing cannot lock the presenter out of a 20+ character passcode.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A public demo anyone can open. Only the presenter can connect a Bilt account to it; visitors
     *   can then search flights and plan game days with it, but cannot book.
     * ============================================================================
     */
    private void publicDemo(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getServletPath();
        boolean read = "GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod());
        if (WEBHOOK_PATH.equals(path) || (read && FRONTEND.matcher(path).matches())) {
            chain.doFilter(request, response);
            return;
        }
        if (path.startsWith("/api/")) {
            String target = path.substring(4);
            // publicDemo is checked again because shared() reuses this allowlist and must never sign in.
            if (publicDemo && demoPasscode.length() >= MIN_PASSCODE
                    && PRESENTER.matcher(request.getMethod() + " " + target).matches()) {
                String given = request.getHeader("X-Demo-Passcode");
                if (given != null && MessageDigest.isEqual(given.getBytes(StandardCharsets.UTF_8),
                        demoPasscode.getBytes(StandardCharsets.UTF_8))) {
                    request.getRequestDispatcher(target).forward(request, response);
                } else {
                    response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                }
                return;
            }
            Pattern allowed = read ? PUBLIC_READS : "POST".equals(request.getMethod()) ? PUBLIC_WRITES : null;
            Pattern page = !publicDemo ? null
                    : read ? DEMO_PAGE_READS : "POST".equals(request.getMethod()) ? DEMO_PAGE_WRITES : null;
            if (allowed != null && allowed.matcher(target).matches()
                    || page != null && page.matcher(target).matches()) {
                request.getRequestDispatcher(target).forward(request, response);
                return;
            }
        }
        response.sendError(HttpServletResponse.SC_FORBIDDEN);
    }
}

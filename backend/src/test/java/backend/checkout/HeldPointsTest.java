package backend.checkout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * ============================================================================
 * @file: HeldPointsTest
 * @module: checkout
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Unit test of GET /rewards re-checking the OPEN sessions that hold redeemed points, including a
 *   failing, unreachable or hanging Bilt. Bilt is a loopback stub; no real service is contacted.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that points spent on an abandoned payment come back, and that the points screen still
 *   answers when Bilt does not.
 * ============================================================================
 */
class HeldPointsTest {

    private final Map<String, String> remote = new ConcurrentHashMap<>();
    private final Queue<String> reads = new ConcurrentLinkedQueue<>();
    private final AtomicInteger created = new AtomicInteger();
    private final AtomicInteger tokenRequests = new AtomicInteger();
    private volatile CountDownLatch readGate = new CountDownLatch(0);
    private volatile CountDownLatch tokenGate = new CountDownLatch(0);
    private volatile int tokenLifetime = 900;
    private HttpServer stub;
    private ExecutorService stubThreads;
    private Rewards rewards;
    private Checkout checkout;
    private CheckoutController controller;

    /**
     * ============================================================================
     * @function: start
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Starts a multi-threaded stub for the token, create (cs_1, cs_2, ...) and read calls, and
     *   builds a Checkout and controller that point only at it. The gates hold replies back.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A pretend Bilt that can be told to stall.
     * ============================================================================
     */
    @BeforeEach
    void start() throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stubThreads = Executors.newCachedThreadPool();
        stub.setExecutor(stubThreads);
        stub.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            exchange.getRequestBody().readAllBytes();
            String body;
            try {
                if (path.equals("/token")) {
                    tokenRequests.incrementAndGet();
                    tokenGate.await();
                    body = "{\"access_token\":\"t\",\"expires_in\":" + tokenLifetime + "}";
                } else if (path.endsWith("/checkout-sessions")) {
                    body = "{\"data\":{\"sessionId\":\"cs_" + created.incrementAndGet()
                            + "\",\"launchCode\":\"lc\",\"expiresAt\":\"2030-01-01T00:00:00Z\"}}";
                } else {
                    String sessionId = path.substring(path.lastIndexOf('/') + 1);
                    reads.add(sessionId);
                    readGate.await();
                    body = "{\"data\":{\"status\":\"" + remote.getOrDefault(sessionId, "OPEN") + "\"}}";
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        stub.start();
        URI url = URI.create("http://127.0.0.1:" + stub.getAddress().getPort() + "/");
        rewards = new Rewards(1, 1, 1);
        checkout = new Checkout(url.resolve("token"), url, url.resolve("checkout/"), "test-client",
                "test-secret", "guest", rewards);
        controller = new CheckoutController(checkout, rewards);
    }

    /**
     * ============================================================================
     * @function: stop
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Releases any stalled reply and shuts the stub down.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Cleanup.
     * ============================================================================
     */
    @AfterEach
    void stop() {
        readGate.countDown();
        tokenGate.countDown();
        stub.stop(0);
        stubThreads.shutdownNow();
    }

    /**
     * ============================================================================
     * @function: create
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Creates a session with one $40 Bilt item, redeeming the given Bilt points.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Starts a payment for dinner.
     * ============================================================================
     */
    private String create(long points) {
        return checkout.createSession(List.of(new Rewards.Item(Rewards.Partner.BILT, "Dinner", 4000)),
                Map.of(Rewards.Partner.BILT, points)).sessionId();
    }

    /**
     * ============================================================================
     * @function: earn
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Completes a $40 session, which awards 40 Bilt points.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Pays for a first dinner.
     * ============================================================================
     */
    private void earn() {
        checkout.completeIfOpen(create(0));
    }

    /**
     * ============================================================================
     * @function: ledgerPoints
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Bilt points in the ledger, without any re-check.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   What is on the books right now.
     * ============================================================================
     */
    private long ledgerPoints() {
        return rewards.accounts().get(Rewards.Partner.BILT).points();
    }

    /**
     * ============================================================================
     * @function: shownPoints
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Bilt points as GET /rewards answers them.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   What the member sees.
     * ============================================================================
     */
    private long shownPoints() {
        return controller.accounts().get(Rewards.Partner.BILT).points();
    }

    /**
     * ============================================================================
     * @function: abandonedCheckoutGivesItsPointsBack
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Bilt reports the session holding 40 points as EXPIRED; GET /rewards alone, with no status
     *   read of that session, shows the 40 points again.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Going back to the cart does not cost you your points.
     * ============================================================================
     */
    @Test
    void abandonedCheckoutGivesItsPointsBack() {
        earn();
        String abandoned = create(40);
        assertEquals(0, ledgerPoints());
        remote.put(abandoned, "EXPIRED");

        assertEquals(40, shownPoints());
        assertEquals("EXPIRED", checkout.status(abandoned).status());
    }

    /**
     * ============================================================================
     * @function: onlyOpenSessionsHoldingPointsAreRead
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A completed session and an OPEN one without redeemed points are not read by GET /rewards.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Bilt is only asked about payments that are sitting on your points.
     * ============================================================================
     */
    @Test
    void onlyOpenSessionsHoldingPointsAreRead() {
        earn();
        create(0);
        String holding = create(40);

        shownPoints();

        assertEquals(List.of(holding), List.copyOf(reads));
    }

    /**
     * ============================================================================
     * @function: unreachableBiltStillAnswersFromTheLedger
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   With the stub shut down, GET /rewards answers from the ledger and the points stay held.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The points screen works even when Bilt is down.
     * ============================================================================
     */
    @Test
    void unreachableBiltStillAnswersFromTheLedger() {
        earn();
        String holding = create(40);
        stub.stop(0);

        assertEquals(0, shownPoints());
        assertEquals("OPEN", checkout.status(holding).status());
    }

    /**
     * ============================================================================
     * @function: hangingBiltDoesNotHangRewards
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Four held sessions whose reads never answer: each GET /rewards returns in under 6s, the
     *   reads run together, and none is started again while one is in flight (the third call is
     *   past the 5s read limit). Late answers still settle the ledger.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A stalled Bilt delays the points screen by a few seconds at most, and the points still come
     *   back once it answers.
     * ============================================================================
     */
    @Test
    void hangingBiltDoesNotHangRewards() throws InterruptedException {
        earn();
        List<String> holding = List.of(create(10), create(10), create(10), create(10));
        readGate = new CountDownLatch(1);

        for (int call = 0; call < 3; call++) {
            Instant before = Instant.now();
            assertEquals(0, shownPoints());
            Duration took = Duration.between(before, Instant.now());
            assertTrue(took.compareTo(Duration.ofSeconds(6)) < 0, "GET /rewards took " + took);
        }
        assertEquals(holding, reads.stream().sorted().toList());

        holding.forEach(sessionId -> remote.put(sessionId, "EXPIRED"));
        readGate.countDown();
        Instant giveUp = Instant.now().plusSeconds(5);
        while (ledgerPoints() != 40 && Instant.now().isBefore(giveUp)) {
            Thread.sleep(20);
        }
        assertEquals(40, ledgerPoints());
    }

    /**
     * ============================================================================
     * @function: hangingTokenEndpointDoesNotQueueTheRechecks
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   With every token already expired and the token endpoint stalled, the three re-checks all
     *   reach it, so no lock is held across the token request.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   One stalled request to Bilt does not line up all the others behind it.
     * ============================================================================
     */
    @Test
    void hangingTokenEndpointDoesNotQueueTheRechecks() {
        tokenLifetime = 0;
        earn();
        create(10);
        create(10);
        create(10);
        int before = tokenRequests.get();
        tokenGate = new CountDownLatch(1);

        shownPoints();

        assertEquals(before + 3, tokenRequests.get());
    }
}

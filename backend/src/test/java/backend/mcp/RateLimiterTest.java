package backend.mcp;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

/**
 * ============================================================================
 * @file: RateLimiterTest
 * @module: mcp
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Drives the token bucket with a fake clock.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof we stay under Bilt's call limit.
 * ============================================================================
 */
class RateLimiterTest {

    /**
     * ============================================================================
     * @function: neverExceedsSixtyInAnyMinute
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Hammers the limiter every 100ms for 3 minutes and checks every 60s window.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Even a runaway loop cannot get a member throttled.
     * ============================================================================
     */
    @Test
    void neverExceedsSixtyInAnyMinute() {
        AtomicLong now = new AtomicLong();
        RateLimiter limiter = new RateLimiter(now::get);
        int[] granted = new int[1800];
        for (int i = 0; i < granted.length; i++) {
            now.set(i * 100_000_000L);
            for (int burst = 0; burst < 100; burst++) {
                if (limiter.tryAcquire()) {
                    granted[i]++;
                }
            }
        }
        for (int start = 0; start + 600 <= granted.length; start++) {
            int total = 0;
            for (int i = start; i < start + 600; i++) {
                total += granted[i];
            }
            assertTrue(total <= 60, "window at " + start + " allowed " + total);
        }
    }
}

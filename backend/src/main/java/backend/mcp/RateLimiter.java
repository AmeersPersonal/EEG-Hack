package backend.mcp;

import java.util.function.LongSupplier;

/**
 * ============================================================================
 * @file: RateLimiter
 * @module: mcp
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Token bucket: capacity 30, refill 30/min, so no 60-second window can exceed 60 calls.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Keeps us within Bilt's limits so a member is never throttled or blocked.
 * ============================================================================
 */
final class RateLimiter {

    private static final int CAPACITY = 30;
    private static final double NANOS_PER_TOKEN = 60e9 / 30;

    private final LongSupplier nanoTime;
    private double available = CAPACITY;
    private long last;

    /**
     * ============================================================================
     * @function: RateLimiter
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Takes a monotonic nanosecond source.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Lets tests prove the limit.
     * ============================================================================
     */
    RateLimiter(LongSupplier nanoTime) {
        this.nanoTime = nanoTime;
        this.last = nanoTime.getAsLong();
    }

    /**
     * ============================================================================
     * @function: tryAcquire
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Non-blocking; refills by elapsed time, then takes one token if present.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   May we call Bilt right now?
     * ============================================================================
     */
    synchronized boolean tryAcquire() {
        long now = nanoTime.getAsLong();
        available = Math.min(CAPACITY, available + (now - last) / NANOS_PER_TOKEN);
        last = now;
        if (available < 1) {
            return false;
        }
        available--;
        return true;
    }
}

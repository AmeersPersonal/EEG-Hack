package backend.mcp;

import java.util.function.LongSupplier;

/**
 * ============================================================================
 * @file: RateLimiter
 * @module: mcp
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Token bucket: 60 permits, refilled continuously at 60 per minute, so bursts
 *   never exceed Bilt's 60 calls/min/member cap. The clock is injected (nanoseconds)
 *   so tests can drive time. Thread-safe.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Keeps the concierge inside Bilt's usage limit so a member is never cut off.
 * ============================================================================
 */
public class RateLimiter {

    private static final double CAPACITY = 60;
    private static final double PER_NANO = 60.0 / 60_000_000_000L;

    private final LongSupplier clock;
    private double permits = CAPACITY;
    private long last;

    /**
     * ============================================================================
     * @function: RateLimiter
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Starts with a full bucket at the clock's current reading.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Sets up the call budget.
     * ============================================================================
     */
    public RateLimiter(LongSupplier clock) {
        this.clock = clock;
        this.last = clock.getAsLong();
    }

    /**
     * ============================================================================
     * @function: tryAcquire
     * @module: mcp
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Refills by elapsed time, then takes one permit if available. Never blocks.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Says whether one more Bilt call fits in this minute's budget.
     * ============================================================================
     */
    public synchronized boolean tryAcquire() {
        long now = clock.getAsLong();
        permits = Math.min(CAPACITY, permits + (now - last) * PER_NANO);
        last = now;
        if (permits < 1) {
            return false;
        }
        permits -= 1;
        return true;
    }
}

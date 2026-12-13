package backend.checkout;

/**
 * ============================================================================
 * @file: PartnerEarnings
 * @module: checkout
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Hook the rewards ledger calls when a purchase tagged with Rewards.Earn is paid or unpaid.
 *   Implemented outside checkout (demo/DemoPartnerEarnings) so checkout keeps no dependency on the
 *   mock data. completed and reversed must be idempotent per sessionId: the ledger may repeat them.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Where dinner-at-a-partner points are paid out and taken back on refunds.
 * ============================================================================
 */
public interface PartnerEarnings {

    /**
     * ============================================================================
     * @function: check
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Validates an earn request before any payment is created. Throws ResponseStatusException
     *   (400 bad input, 404 unknown fan or partner, 409 consent, 503 turned off).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Says up front if the chosen points can't be earned, before you pay.
     * ============================================================================
     */
    void check(Rewards.Earn earn);

    /**
     * ============================================================================
     * @function: completed
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The purchase is paid: credit points on paidCents (what was paid, not points redeemed).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   You paid, so you earn.
     * ============================================================================
     */
    void completed(String sessionId, Rewards.Earn earn, long paidCents);

    /**
     * ============================================================================
     * @function: reversed
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A paid purchase was refunded: take back what completed credited.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Refunded, so the points go back.
     * ============================================================================
     */
    void reversed(String sessionId);
}

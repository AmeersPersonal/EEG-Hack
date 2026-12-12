package backend.checkout;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * ============================================================================
 * @file: CheckoutController
 * @module: checkout
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Local HTTP API for the UI. POSTs require an X-Concierge header so cross-site forms cannot
 *   trigger them.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   The app's "pay" and "did it work?" buttons.
 * ============================================================================
 */
@RestController
public class CheckoutController {

    private final Checkout checkout;
    private final Rewards rewards;

    /**
     * ============================================================================
     * @function: CheckoutController
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Constructor injection.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    CheckoutController(Checkout checkout, Rewards rewards) {
        this.checkout = checkout;
        this.rewards = rewards;
    }

    /**
     * ============================================================================
     * @function: ItemsRequest
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Body: items, plus optional points to redeem per partner, plus an optional earn
     *   {lavaFanId, diningPartnerId, program: BILT|LAVA} for paying at a dining partner.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   What is being bought, which points to use, and which points the dinner should earn.
     * ============================================================================
     */
    record ItemsRequest(List<Rewards.Item> items, Map<Rewards.Partner, Long> redeemPoints, Rewards.Earn earn) {
    }

    /**
     * ============================================================================
     * @function: create
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /checkout/sessions. Returns {sessionId, checkoutUrl, expiresAt}. With earn, the earn
     *   choice is validated first (400/404/409/503) and credited when the payment completes.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Starts paying.
     * ============================================================================
     */
    @PostMapping("/checkout/sessions")
    Checkout.Session create(@RequestHeader("X-Concierge") String marker, @RequestBody ItemsRequest request) {
        return checkout.createSession(request.items(), request.redeemPoints(), request.earn());
    }

    /**
     * ============================================================================
     * @function: status
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /checkout/sessions/{id}. Reconciles with Bilt while the session is OPEN.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows the payment result.
     * ============================================================================
     */
    @GetMapping("/checkout/sessions/{sessionId}")
    Checkout.Status status(@PathVariable String sessionId) {
        return checkout.refresh(sessionId);
    }

    /**
     * ============================================================================
     * @function: purchase
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /checkout/sessions/{id}/rewards.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows the split receipt.
     * ============================================================================
     */
    @GetMapping("/checkout/sessions/{sessionId}/rewards")
    Rewards.Purchase purchase(@PathVariable String sessionId) {
        return rewards.purchase(sessionId);
    }

    /**
     * ============================================================================
     * @function: accounts
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /rewards. First re-checks the OPEN sessions holding redeemed points (waits at most 3s),
     *   then returns both partner accounts from the local ledger, even if Bilt did not answer.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Your points and what each partner has been paid, with points from abandoned payments given
     *   back.
     * ============================================================================
     */
    @GetMapping("/rewards")
    Map<Rewards.Partner, Rewards.Account> accounts() {
        checkout.refreshHeld();
        return rewards.accounts();
    }
}

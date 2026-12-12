package backend.checkout;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * ============================================================================
 * @file: CheckoutController
 * @module: checkout
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   HTTP face of Checkout and Rewards. The browser only ever gets Session
 *   (sessionId, cst_ token, expiresAt); the client secret never leaves Checkout.
 *     POST /checkout/session              -> Session
 *     GET  /checkout/session/{id}         -> Status
 *     POST /checkout/session/{id}/cancel  -> Status
 *     POST /checkout/session/{id}/items   {items[], redeemPoints{}} -> Purchase
 *     GET  /checkout/session/{id}/items   -> Purchase
 *     GET  /rewards                       -> points and spend per partner
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   "Check out with Bilt": opens a secure guest checkout and tracks points earned.
 * ============================================================================
 */
@RestController
public class CheckoutController {

    record ItemsRequest(List<Rewards.Item> items, Map<Rewards.Partner, Long> redeemPoints) {
    }

    private final Checkout checkout;
    private final Rewards rewards;

    /**
     * ============================================================================
     * @function: CheckoutController
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Injects Checkout and Rewards.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wires up checkout.
     * ============================================================================
     */
    public CheckoutController(Checkout checkout, Rewards rewards) {
        this.checkout = checkout;
        this.rewards = rewards;
    }

    /**
     * ============================================================================
     * @function: create
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Creates a staging session (Idempotency-Key set inside Checkout). 503 if creds/lookup URL unset.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Opens a checkout.
     * ============================================================================
     */
    @PostMapping("/checkout/session")
    public Checkout.Session create() {
        return checkout.createSession();
    }

    /**
     * ============================================================================
     * @function: status
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Local session status; 404 if unknown.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows whether payment is open, done or cancelled.
     * ============================================================================
     */
    @GetMapping("/checkout/session/{id}")
    public Checkout.Status status(@PathVariable String id) {
        return checkout.status(id);
    }

    /**
     * ============================================================================
     * @function: cancel
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Cancels at Bilt and locally.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Cancels a checkout.
     * ============================================================================
     */
    @PostMapping("/checkout/session/{id}/cancel")
    public Checkout.Status cancel(@PathVariable String id) {
        return checkout.cancel(id);
    }

    /**
     * ============================================================================
     * @function: addItems
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Records the cart against an OPEN session and computes points per partner.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Puts the cart on the bill and shows points to earn or spend.
     * ============================================================================
     */
    @PostMapping("/checkout/session/{id}/items")
    public Rewards.Purchase addItems(@PathVariable String id, @RequestBody ItemsRequest request) {
        return checkout.addItems(id, request.items(), request.redeemPoints());
    }

    /**
     * ============================================================================
     * @function: purchase
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The recorded purchase for a session; 404 if none.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows what's on the bill.
     * ============================================================================
     */
    @GetMapping("/checkout/session/{id}/items")
    public Rewards.Purchase purchase(@PathVariable String id) {
        return rewards.purchase(id);
    }

    /**
     * ============================================================================
     * @function: accounts
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Points and paid cents per partner (in-memory demo ledger).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows points balances.
     * ============================================================================
     */
    @GetMapping("/rewards")
    public Map<Rewards.Partner, Rewards.Account> accounts() {
        return rewards.accounts();
    }
}

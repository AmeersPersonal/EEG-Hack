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
 *   The app's "pay", "cancel" and "did it work?" buttons.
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
     * @function: create
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /checkout/sessions. Returns {sessionId, token, expiresAt}.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Starts paying.
     * ============================================================================
     */
    @PostMapping("/checkout/sessions")
    Checkout.Session create(@RequestHeader("X-Concierge") String marker) {
        return checkout.createSession();
    }

    /**
     * ============================================================================
     * @function: cancel
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /checkout/sessions/{id}/cancel.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Cancels a payment.
     * ============================================================================
     */
    @PostMapping("/checkout/sessions/{sessionId}/cancel")
    Checkout.Status cancel(@PathVariable String sessionId, @RequestHeader("X-Concierge") String marker) {
        return checkout.cancel(sessionId);
    }

    /**
     * ============================================================================
     * @function: status
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   GET /checkout/sessions/{id}. Local state only.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows the payment result.
     * ============================================================================
     */
    @GetMapping("/checkout/sessions/{sessionId}")
    Checkout.Status status(@PathVariable String sessionId) {
        return checkout.status(sessionId);
    }

    /**
     * ============================================================================
     * @function: ItemsRequest
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Body: items, plus optional points to redeem per partner.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   What was bought and which points to use.
     * ============================================================================
     */
    record ItemsRequest(List<Rewards.Item> items, Map<Rewards.Partner, Long> redeemPoints) {
    }

    /**
     * ============================================================================
     * @function: addItems
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   POST /checkout/sessions/{id}/items. Returns the split purchase.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Splits the bill between Bilt and LAVA.
     * ============================================================================
     */
    @PostMapping("/checkout/sessions/{sessionId}/items")
    Rewards.Purchase addItems(@PathVariable String sessionId, @RequestHeader("X-Concierge") String marker,
                              @RequestBody ItemsRequest request) {
        return checkout.addItems(sessionId, request.items(), request.redeemPoints());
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
     *   GET /rewards. Both partner accounts from the local ledger.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Your points and what each partner has been paid.
     * ============================================================================
     */
    @GetMapping("/rewards")
    Map<Rewards.Partner, Rewards.Account> accounts() {
        return rewards.accounts();
    }
}

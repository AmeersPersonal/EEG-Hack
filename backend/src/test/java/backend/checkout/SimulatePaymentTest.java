package backend.checkout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/**
 * ============================================================================
 * @file: SimulatePaymentTest
 * @module: checkout
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Unit test of the no-webhook-key fallback. No network calls.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that the demo payment button works once and only for open payments.
 * ============================================================================
 */
class SimulatePaymentTest {

    /**
     * ============================================================================
     * @function: completesOpenSessionOnce
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   With no key: OPEN becomes COMPLETED, a second call is 409, an unknown id is 404.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A demo payment cannot be counted twice.
     * ============================================================================
     */
    @Test
    void completesOpenSessionOnce() {
        URI local = URI.create("http://127.0.0.1:1");
        Checkout checkout = new Checkout(local, local, local, "", "", "guest", new Rewards(1, 1, 1));
        WebhookController controller = new WebhookController(checkout, "");
        checkout.apply("cs_1", "OPEN", Instant.EPOCH);

        assertEquals("COMPLETED", controller.simulatePayment("cs_1", "1").status());
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> controller.simulatePayment("cs_1", "1")).getStatusCode().value());
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> controller.simulatePayment("nope", "1")).getStatusCode().value());
    }
}

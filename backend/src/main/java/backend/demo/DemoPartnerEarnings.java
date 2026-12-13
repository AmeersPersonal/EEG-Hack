package backend.demo;

import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import backend.checkout.PartnerEarnings;
import backend.checkout.Rewards;

/**
 * ============================================================================
 * @file: DemoPartnerEarnings
 * @module: demo
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Implements checkout's PartnerEarnings hook on the SIMULATED mock data (lava-mock
 *   PartnerEarningsService). The checkout session id is the earning's reference, so repeated
 *   status changes earn or reverse at most once. Logs session ids and outcomes only, never member
 *   data.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Pays the demo fan's dining-partner points into the program they picked once their payment
 *   goes through, and takes them back on a refund.
 * ============================================================================
 */
@Component
public class DemoPartnerEarnings implements PartnerEarnings {

    private static final Logger log = LoggerFactory.getLogger(DemoPartnerEarnings.class);

    private final DemoData data;

    /**
     * ============================================================================
     * @function: DemoPartnerEarnings
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Constructor injection.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Wiring only.
     * ============================================================================
     */
    public DemoPartnerEarnings(DemoData data) {
        this.data = data;
    }

    /**
     * ============================================================================
     * @function: check
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Read-only lava-mock check; an error envelope becomes a ResponseStatusException with the
     *   envelope's message (404 fan or partner, 400 program, 409 consent). 503 if demo data is off.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   "Not linked, so you can only earn team points here" before you pay.
     * ============================================================================
     */
    @Override
    public void check(Rewards.Earn earn) {
        Map<String, Object> result = data.run(s -> s.partnerEarnings()
                .check(earn.lavaFanId(), earn.diningPartnerId(), earn.program().name()));
        HttpStatus status = DemoData.httpStatus(result);
        if (status != HttpStatus.OK) {
            throw new ResponseStatusException(status, String.valueOf(result.get("message")));
        }
    }

    /**
     * ============================================================================
     * @function: completed
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Earns on paidCents with the session id as reference. Nothing for 0 cents (all paid with
     *   points). An error result (for example consent withdrawn since the check) is logged.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The dinner's points arrive.
     * ============================================================================
     */
    @Override
    public void completed(String sessionId, Rewards.Earn earn, long paidCents) {
        if (paidCents < 1) {
            return;
        }
        Map<String, Object> result = data.run(s -> s.partnerEarnings().earn(sessionId, earn.lavaFanId(),
                earn.diningPartnerId(), earn.program().name(), paidCents));
        if ("error".equals(result.get("status"))) {
            log.warn("SIMULATED partner earning for session {} not credited: {}", sessionId, result.get("reason"));
        }
    }

    /**
     * ============================================================================
     * @function: reversed
     * @module: demo
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Reverses the earning whose reference is the session id. Unknown reference (nothing was
     *   earned, e.g. 0 cents paid) is fine and silent.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A refund takes the dinner's points back.
     * ============================================================================
     */
    @Override
    public void reversed(String sessionId) {
        Map<String, Object> result = data.run(s -> s.partnerEarnings().reverse(sessionId));
        if ("error".equals(result.get("status")) && !"earning_not_found".equals(result.get("reason"))) {
            log.warn("SIMULATED partner earning for session {} not reversed: {}", sessionId, result.get("reason"));
        }
    }
}

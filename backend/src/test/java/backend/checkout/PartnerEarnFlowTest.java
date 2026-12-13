package backend.checkout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.example.lavamock.DataPaths;

import backend.checkout.Rewards.Earn;
import backend.checkout.Rewards.Item;
import backend.checkout.Rewards.Partner;
import backend.demo.DemoData;
import backend.demo.DemoPartnerEarnings;

/**
 * ============================================================================
 * @file: PartnerEarnFlowTest
 * @module: checkout
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Drives the rewards ledger's status changes with the real demo hook over temp copies of the
 *   SIMULATED seeds. No Bilt calls: settle is called the way Checkout.apply would.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Proof that paying at a dining partner earns once, in the chosen program, only when the
 *   payment completes, and that a refund takes it back.
 * ============================================================================
 */
class PartnerEarnFlowTest {

    @TempDir
    Path tmp;

    private DemoData data;
    private Rewards rewards;

    /**
     * ============================================================================
     * @function: setUp
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Temp seeds, a 1-point-per-dollar ledger and the demo hook.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   A throwaway copy of the demo for each test.
     * ============================================================================
     */
    @BeforeEach
    void setUp() throws Exception {
        for (String file : new String[] {DataPaths.SQL_FILE, DataPaths.JSON_FILE}) {
            Files.copy(Path.of("..", "mock-data", file), tmp.resolve(file));
        }
        data = new DemoData(true, tmp.toString());
        rewards = new Rewards(1, 1, 1);
        rewards.setPartnerEarnings(new DemoPartnerEarnings(data));
    }

    /**
     * ============================================================================
     * @function: earnsOnlyWhenPaidAndOnlyOnce
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   OPEN earns nothing; COMPLETED earns 500 KnicksPoints on $40 (5/$ x 2.5); a repeated
     *   COMPLETED changes nothing; REVERSED takes them back. Bilt balance never moves.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Points arrive when you pay, once, and leave on a refund.
     * ============================================================================
     */
    @Test
    void earnsOnlyWhenPaidAndOnlyOnce() {
        rewards.record("cs_a", List.of(new Item(Partner.BILT, "Noodles", 4000)), null,
                new Earn("LVA-2003", "DP-NYC-01", Partner.LAVA));
        assertEquals(6317L, teamBalance("LVA-2003"));

        rewards.settle("cs_a", "COMPLETED");
        assertEquals(6817L, teamBalance("LVA-2003"));
        rewards.settle("cs_a", "COMPLETED");
        assertEquals(6817L, teamBalance("LVA-2003"));
        assertEquals(131900L, biltBalance("BLT-1003"));

        rewards.settle("cs_a", "REVERSED");
        assertEquals(6317L, teamBalance("LVA-2003"));
        assertEquals("LAVA", rewards.purchase("cs_a").earn().program().name());
    }

    /**
     * ============================================================================
     * @function: earnsOnWhatWasPaidNotOnPointsRedeemed
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A paid $50 BILT purchase gives the ledger 50 BILT points; spending them on a $40 dinner
     *   leaves $39.50 paid, which earns floor(3950 x 1 x 2.5 / 100) = 98 Bilt Points in the demo data.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   You earn on money you paid, not on the part covered by points.
     * ============================================================================
     */
    @Test
    void earnsOnWhatWasPaidNotOnPointsRedeemed() {
        rewards.record("seed", List.of(new Item(Partner.BILT, "Rent", 5000)), null);
        rewards.settle("seed", "COMPLETED");
        rewards.record("cs_b", List.of(new Item(Partner.BILT, "Noodles", 4000)), Map.of(Partner.BILT, 50L),
                new Earn("LVA-2003", "DP-NYC-01", Partner.BILT));
        rewards.settle("cs_b", "COMPLETED");
        assertEquals(131998L, biltBalance("BLT-1003"));
        assertEquals(6317L, teamBalance("LVA-2003"));
    }

    /**
     * ============================================================================
     * @function: cancelledPaymentEarnsNothing
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   OPEN to CANCELLED never calls completed, so no earning row exists.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   No payment, no points.
     * ============================================================================
     */
    @Test
    void cancelledPaymentEarnsNothing() {
        rewards.record("cs_c", List.of(new Item(Partner.BILT, "Tacos", 2000)), null,
                new Earn("LVA-2004", "DP-LAX-01", Partner.LAVA));
        rewards.settle("cs_c", "CANCELLED");
        Map<String, Object> history = data.run(s -> s.partnerEarnings().list("LVA-2004"));
        assertEquals(0, ((List<?>) history.get("earnings")).size());
        assertEquals(2400L, teamBalance("LVA-2004"));
    }

    /**
     * ============================================================================
     * @function: checkRefusesBeforePayment
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   checkEarn: 400 missing fields, 404 unknown partner or fan, 409 Bilt Points for an unlinked
     *   fan, 503 with no hook. Team points for the unlinked fan are allowed.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   You hear "not possible" before paying, never after.
     * ============================================================================
     */
    @Test
    void checkRefusesBeforePayment() {
        assertEquals(HttpStatus.BAD_REQUEST, statusOf(() -> rewards.checkEarn(new Earn("LVA-2003", " ", Partner.LAVA))));
        assertEquals(HttpStatus.NOT_FOUND,
                statusOf(() -> rewards.checkEarn(new Earn("LVA-2003", "DP-NOPE", Partner.LAVA))));
        assertEquals(HttpStatus.NOT_FOUND,
                statusOf(() -> rewards.checkEarn(new Earn("LVA-9999", "DP-NYC-01", Partner.LAVA))));
        assertEquals(HttpStatus.CONFLICT,
                statusOf(() -> rewards.checkEarn(new Earn("LVA-2004", "DP-LAX-01", Partner.BILT))));
        rewards.checkEarn(new Earn("LVA-2004", "DP-LAX-01", Partner.LAVA));
        rewards.checkEarn(null);

        Rewards unhooked = new Rewards(1, 1, 1);
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE,
                statusOf(() -> unhooked.checkEarn(new Earn("LVA-2003", "DP-NYC-01", Partner.LAVA))));
    }

    /**
     * ============================================================================
     * @function: statusOf
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The HTTP status a call fails with.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Test helper.
     * ============================================================================
     */
    private static HttpStatus statusOf(Runnable call) {
        return HttpStatus.valueOf(assertThrows(ResponseStatusException.class, call::run).getStatusCode().value());
    }

    /**
     * ============================================================================
     * @function: teamBalance
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A demo fan's team points balance.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Test helper.
     * ============================================================================
     */
    private long teamBalance(String fan) {
        return ((Number) data.run(s -> s.teamPoints().getTeamPoints(fan)).get("balance")).longValue();
    }

    /**
     * ============================================================================
     * @function: biltBalance
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   A demo member's Bilt Points balance in the mock SQL.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Test helper.
     * ============================================================================
     */
    private long biltBalance(String member) {
        return ((Number) data.run(s -> Map.of("b",
                s.identityStore().findMember(member).orElseThrow().get("points_balance"))).get("b")).longValue();
    }
}

package backend.checkout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import backend.checkout.Rewards.Account;
import backend.checkout.Rewards.Item;
import backend.checkout.Rewards.Partner;

/**
 * ============================================================================
 * @file: RewardsTest
 * @module: checkout
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   Unit test of redemption limits, holds, release and reversal in the rewards ledger.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Automated proof that points can't be overspent and refunds give them back.
 * ============================================================================
 */
class RewardsTest {

    /**
     * ============================================================================
     * @function: redeemsCancelsAndReverses
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Earns LAVA points, rejects using them on Bilt items, holds them, releases on cancel,
     *   then spends and reverses them.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   LAVA points cover LAVA items only.
     * ============================================================================
     */
    @Test
    void redeemsCancelsAndReverses() {
        Rewards rewards = new Rewards(1, 2, 1);
        List<Item> ticket = List.of(new Item(Partner.LAVA, "Ticket", 5000));
        rewards.record("a", ticket, null);
        rewards.settle("a", "COMPLETED");
        rewards.settle("a", "COMPLETED");
        assertEquals(new Account(100, 5000), rewards.accounts().get(Partner.LAVA));

        List<Item> dinner = List.of(new Item(Partner.BILT, "Dinner", 5000));
        assertThrows(ResponseStatusException.class, () -> rewards.record("b", dinner, Map.of(Partner.LAVA, 100L)));
        assertThrows(ResponseStatusException.class, () -> rewards.record("b", ticket, Map.of(Partner.LAVA, 101L)));

        rewards.record("c", ticket, Map.of(Partner.LAVA, 100L));
        assertEquals(new Account(0, 5000), rewards.accounts().get(Partner.LAVA));
        rewards.settle("c", "CANCELLED");
        assertEquals(new Account(100, 5000), rewards.accounts().get(Partner.LAVA));

        rewards.record("d", ticket, Map.of(Partner.LAVA, 100L));
        rewards.settle("d", "COMPLETED");
        assertEquals(new Account(98, 9900), rewards.accounts().get(Partner.LAVA));
        rewards.settle("d", "REVERSED");
        assertEquals(new Account(100, 5000), rewards.accounts().get(Partner.LAVA));
        assertEquals(new Account(0, 0), rewards.accounts().get(Partner.BILT));
    }

    /**
     * ============================================================================
     * @function: memberChoosesProgramOnOverlap
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   With points in both programs, the same dinner is bought under each one; only the chosen
     *   program's balance changes.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The member picks which points to use, and the other points stay put.
     * ============================================================================
     */
    @Test
    void memberChoosesProgramOnOverlap() {
        for (Partner chosen : Partner.values()) {
            Rewards rewards = new Rewards(1, 1, 1);
            Partner other = chosen == Partner.BILT ? Partner.LAVA : Partner.BILT;
            rewards.record("seed", List.of(new Item(Partner.BILT, "Rent", 5000),
                    new Item(Partner.LAVA, "Ticket", 5000)), null);
            rewards.settle("seed", "COMPLETED");
            Account untouched = rewards.accounts().get(other);

            rewards.record("dinner", List.of(new Item(chosen, "Game-day dinner", 3000)), Map.of(chosen, 50L));
            rewards.settle("dinner", "COMPLETED");

            assertEquals(new Account(29, 7950), rewards.accounts().get(chosen));
            assertEquals(untouched, rewards.accounts().get(other));
        }
    }
}

package backend.checkout;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * ============================================================================
 * @file: Rewards
 * @module: checkout
 * ----------------------------------------------------------------------------
 * [DEV SUMMARY]:
 *   In-memory ledger that splits a purchase between Bilt and LAVA and tracks each program's
 *   points. Moves no money and touches no real account: Bilt Checkout cannot split a payment
 *   and there is no LAVA payment or points API. Earn and redeem rates are demo values.
 *
 * [CLIENT / PRODUCT SUMMARY]:
 *   Shows what Bilt and LAVA are each owed for what you bought. Points from each program can
 *   cover that program's items, and you earn points in each based on what you spent there.
 * ============================================================================
 */
@Component
public class Rewards {

    private static final Logger log = LoggerFactory.getLogger(Rewards.class);
    private static final long MAX_ITEM_CENTS = 10_000_000;
    private static final int MAX_ITEMS = 50;
    private static final int MAX_PURCHASES = 1000;

    /**
     * ============================================================================
     * @function: Partner
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Who sells an item and which points program applies to it.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Bilt or LAVA.
     * ============================================================================
     */
    public enum Partner {
        BILT, LAVA
    }

    /**
     * ============================================================================
     * @function: Item
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One purchased item; amountCents is its whole line total.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Something the member bought.
     * ============================================================================
     */
    public record Item(Partner partner, String description, long amountCents) {
    }

    /**
     * ============================================================================
     * @function: Share
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   One partner's part of a purchase: payableCents = subtotalCents - redeemed value.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   What one partner is owed, what points covered, and what you earn.
     * ============================================================================
     */
    public record Share(long subtotalCents, long pointsRedeemed, long payableCents, long pointsEarned) {
    }

    /**
     * ============================================================================
     * @function: Purchase
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Items of one checkout session, split by partner, with the session status applied so far.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   The receipt, split between Bilt and LAVA.
     * ============================================================================
     */
    public record Purchase(String sessionId, String status, Map<Partner, Share> shares, Earn earn) {
    }

    /**
     * ============================================================================
     * @function: Earn
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Optional tag on a purchase: the demo fan who paid at a dining partner and the ONE program
     *   (BILT or LAVA) that earns for it. Credited through PartnerEarnings when the purchase is paid.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   "I ate at this partner; give me Bilt Points" (or team points).
     * ============================================================================
     */
    public record Earn(String lavaFanId, String diningPartnerId, Partner program) {
    }

    /**
     * ============================================================================
     * @function: Account
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Ledger totals for one partner. points excludes those held by unfinished purchases.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Your points with a partner, and how much that partner has been paid.
     * ============================================================================
     */
    public record Account(long points, long paidCents) {
    }

    private final Map<Partner, Long> pointsPerDollar = new EnumMap<>(Partner.class);
    private final long centsPerPoint;
    private final long biltMinRedeemSubtotalCents;
    private final Map<Partner, Account> accounts = new EnumMap<>(Partner.class);
    private final Map<String, Purchase> purchases = new LinkedHashMap<>();
    private PartnerEarnings partnerEarnings;

    /**
     * ============================================================================
     * @function: Rewards
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Rates only, with no Bilt redemption minimum. For tests that are not about the minimum.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Sets how fast points are earned and what they are worth.
     * ============================================================================
     */
    public Rewards(long biltRate, long lavaRate, long centsPerPoint) {
        this(biltRate, lavaRate, centsPerPoint, 0);
    }

    /**
     * ============================================================================
     * @function: Rewards (with Bilt minimum)
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Reads the demo rates and the Bilt redemption minimum (rewards.bilt.min-redeem-subtotal-cents,
     *   0 turns it off) and opens both accounts at zero. Throws on negative values.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Sets how fast points are earned, what they are worth, and the smallest Bilt purchase
     *   that points can be used on (like Bilt's Shop With Points minimum).
     * ============================================================================
     */
    @Autowired
    public Rewards(@Value("${rewards.bilt.points-per-dollar:1}") long biltRate,
                   @Value("${rewards.lava.points-per-dollar:1}") long lavaRate,
                   @Value("${rewards.cents-per-point:1}") long centsPerPoint,
                   @Value("${rewards.bilt.min-redeem-subtotal-cents:1001}") long biltMinRedeemSubtotalCents) {
        if (biltRate < 0 || lavaRate < 0 || centsPerPoint < 1 || biltMinRedeemSubtotalCents < 0) {
            throw new IllegalStateException("Reward rates and minimums must be zero or more, and a point worth at least 1 cent.");
        }
        pointsPerDollar.put(Partner.BILT, biltRate);
        pointsPerDollar.put(Partner.LAVA, lavaRate);
        this.centsPerPoint = centsPerPoint;
        this.biltMinRedeemSubtotalCents = biltMinRedeemSubtotalCents;
        for (Partner partner : Partner.values()) {
            accounts.put(partner, new Account(0, 0));
        }
    }

    /**
     * ============================================================================
     * @function: setPartnerEarnings
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Optional setter injection of the earn hook, so the ledger works (and tests construct it)
     *   without one. With no hook, purchases tagged with Earn are refused with 503.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Turns on points for dining at partners.
     * ============================================================================
     */
    @Autowired(required = false)
    public synchronized void setPartnerEarnings(PartnerEarnings partnerEarnings) {
        this.partnerEarnings = partnerEarnings;
    }

    /**
     * ============================================================================
     * @function: checkEarn
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Nothing for null. Otherwise 400 unless lavaFanId, diningPartnerId and program are set, 503
     *   without a hook, then the hook's own checks. Changes nothing.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Confirms the points you picked can be earned before you pay.
     * ============================================================================
     */
    void checkEarn(Earn earn) {
        if (earn == null) {
            return;
        }
        if (isBlank(earn.lavaFanId()) || isBlank(earn.diningPartnerId()) || earn.program() == null) {
            throw bad("earn needs lavaFanId, diningPartnerId and program (BILT or LAVA).");
        }
        PartnerEarnings hook;
        synchronized (this) {
            hook = partnerEarnings;
        }
        if (hook == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Partner earning is not available.");
        }
        hook.check(earn);
    }

    /**
     * ============================================================================
     * @function: quote
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Splits items by partner and checks amounts and points without changing any balance. 400 for
     *   bad input or for Bilt points on a Bilt subtotal under the minimum, 409 for too few points.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Works out the split before a payment is started.
     * ============================================================================
     */
    synchronized Map<Partner, Share> quote(List<Item> items, Map<Partner, Long> redeemPoints) {
        if (items == null || items.isEmpty() || items.size() > MAX_ITEMS) {
            throw bad("Send between 1 and " + MAX_ITEMS + " items.");
        }
        Map<Partner, Long> subtotals = new EnumMap<>(Partner.class);
        for (Item item : items) {
            if (item == null || item.partner() == null || item.amountCents() < 1
                    || item.amountCents() > MAX_ITEM_CENTS) {
                throw bad("Each item needs a partner and an amountCents from 1 to " + MAX_ITEM_CENTS + ".");
            }
            subtotals.merge(item.partner(), item.amountCents(), Long::sum);
        }

        Map<Partner, Share> shares = new EnumMap<>(Partner.class);
        for (Partner partner : Partner.values()) {
            long subtotal = subtotals.getOrDefault(partner, 0L);
            Long requested = redeemPoints == null ? null : redeemPoints.get(partner);
            long redeem = requested == null ? 0 : requested;
            if (redeem < 0 || redeem > subtotal / centsPerPoint) {
                throw bad(partner + " points can only cover " + partner + " items, up to their price.");
            }
            if (redeem > 0 && partner == Partner.BILT && subtotal < biltMinRedeemSubtotalCents) {
                throw bad("Bilt Points can only be used on Bilt items totaling at least "
                        + dollars(biltMinRedeemSubtotalCents) + ".");
            }
            if (redeem > accounts.get(partner).points()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Not enough " + partner + " points.");
            }
            long payable = subtotal - redeem * centsPerPoint;
            shares.put(partner, new Share(subtotal, redeem, payable, payable * pointsPerDollar.get(partner) / 100));
        }

        return Map.copyOf(shares);
    }

    /**
     * ============================================================================
     * @function: record
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Records a session's split and holds the redeemed points. Nothing is paid or earned until
     *   settle(COMPLETED). Errors as quote, plus 409 for a second purchase on a session. All
     *   checks run before any balance changes.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Writes up the bill before payment and sets aside the points you chose to use.
     * ============================================================================
     */
    synchronized Purchase record(String sessionId, List<Item> items, Map<Partner, Long> redeemPoints) {
        return record(sessionId, items, redeemPoints, null);
    }

    /**
     * ============================================================================
     * @function: record (with earn)
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   As record, and tags the purchase with an Earn (checked earlier by checkEarn) or null.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Writes up the bill and remembers which points the dinner should earn.
     * ============================================================================
     */
    synchronized Purchase record(String sessionId, List<Item> items, Map<Partner, Long> redeemPoints, Earn earn) {
        Map<Partner, Share> shares = quote(items, redeemPoints);
        if (purchases.containsKey(sessionId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This session already has its items.");
        }
        Purchase purchase = new Purchase(sessionId, "OPEN", shares, earn);
        post(purchase, 1);
        purchases.put(sessionId, purchase);
        if (purchases.size() > MAX_PURCHASES) {
            purchases.remove(purchases.keySet().iterator().next());
        }
        return purchase;
    }

    /**
     * ============================================================================
     * @function: settle
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Moves a purchase to a checkout status by undoing the old status's postings and applying
     *   the new ones, so repeats are harmless. Unknown sessions are ignored. A balance can go
     *   negative if points were spent before their purchase was reversed. For a purchase tagged
     *   with Earn, entering COMPLETED calls PartnerEarnings.completed with the total paid, and
     *   leaving it calls reversed; a hook failure is logged and never undoes the payment.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Paid: partners are credited and you earn points, including dining-partner points in the
     *   program you picked. Cancelled, expired or refunded: it is all undone and your points come
     *   back.
     * ============================================================================
     */
    synchronized void settle(String sessionId, String status) {
        Purchase old = purchases.get(sessionId);
        if (old == null) {
            return;
        }
        Purchase updated = new Purchase(sessionId, status, old.shares(), old.earn());
        post(old, -1);
        post(updated, 1);
        purchases.put(sessionId, updated);

        boolean wasPaid = old.status().equals("COMPLETED");
        boolean nowPaid = status.equals("COMPLETED");
        if (old.earn() == null || partnerEarnings == null || wasPaid == nowPaid) {
            return;
        }
        try {
            if (nowPaid) {
                long paid = old.shares().values().stream().mapToLong(Share::payableCents).sum();
                partnerEarnings.completed(sessionId, old.earn(), paid);
            } else {
                partnerEarnings.reversed(sessionId);
            }
        } catch (RuntimeException e) {
            log.warn("Partner earning for session {} failed: {}", sessionId, e.getMessage());
        }
    }

    /**
     * ============================================================================
     * @function: purchase
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   The purchase recorded for a session; 404 if none.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Look up a receipt.
     * ============================================================================
     */
    public synchronized Purchase purchase(String sessionId) {
        Purchase purchase = purchases.get(sessionId);
        if (purchase == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No items recorded for this session.");
        }
        return purchase;
    }

    /**
     * ============================================================================
     * @function: heldSessions
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Snapshot of the session ids whose OPEN purchase holds redeemed points. Returns a copy so
     *   the caller can ask Checkout about them without holding this lock.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Which unfinished payments are sitting on your points.
     * ============================================================================
     */
    synchronized List<String> heldSessions() {
        return purchases.values().stream()
                .filter(purchase -> purchase.status().equals("OPEN")
                        && purchase.shares().values().stream().anyMatch(share -> share.pointsRedeemed() > 0))
                .map(Purchase::sessionId)
                .toList();
    }

    /**
     * ============================================================================
     * @function: accounts
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Snapshot of both partner accounts.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Your points and each partner's takings.
     * ============================================================================
     */
    public synchronized Map<Partner, Account> accounts() {
        return Map.copyOf(accounts);
    }

    /**
     * ============================================================================
     * @function: post
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Applies (sign 1) or undoes (sign -1) what a purchase's status means for the accounts:
     *   OPEN holds redeemed points; COMPLETED also pays and awards; anything else is nothing.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Updates the running totals.
     * ============================================================================
     */
    private void post(Purchase purchase, int sign) {
        boolean paid = purchase.status().equals("COMPLETED");
        if (!paid && !purchase.status().equals("OPEN")) {
            return;
        }
        purchase.shares().forEach((partner, share) -> {
            Account account = accounts.get(partner);
            long points = (paid ? share.pointsEarned() : 0) - share.pointsRedeemed();
            long cents = paid ? share.payableCents() : 0;
            accounts.put(partner, new Account(account.points() + sign * points, account.paidCents() + sign * cents));
        });
    }

    /**
     * ============================================================================
     * @function: bad
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Builds a 400 error.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Explains what was wrong with a request.
     * ============================================================================
     */
    private static ResponseStatusException bad(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    /**
     * ============================================================================
     * @function: dollars
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Formats whole cents as "$D.CC" for error messages (non-negative input).
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Shows an amount as a price, like $10.01.
     * ============================================================================
     */
    static String dollars(long cents) {
        return String.format("$%d.%02d", cents / 100, cents % 100);
    }

    /**
     * ============================================================================
     * @function: isBlank
     * @module: checkout
     * ----------------------------------------------------------------------------
     * [DEV SUMMARY]:
     *   Null or whitespace.
     *
     * [CLIENT / PRODUCT SUMMARY]:
     *   Checks a field was filled in.
     * ============================================================================
     */
    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}

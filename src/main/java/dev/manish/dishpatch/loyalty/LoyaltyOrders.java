package dev.manish.dishpatch.loyalty;

import dev.manish.dishpatch.loyalty.LoyaltyQuotes.Earn;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes.PricedLine;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Points on orders (KAN-123, KAN-124): spending them when an order is placed, earning them when it
 * is paid or completed, and taking them back or giving them back when it is cancelled, abandoned or
 * refunded (BR-015). The order and payment modules call these methods; loyalty never listens to
 * their events (ADR 0002). Every method is safe to call again: a repeated call changes nothing.
 *
 * <p>Only signed-in customers who are in the program, ordering at a location where the program
 * runs, spend or earn. For anyone else {@link #place} spends nothing and records nothing, and the
 * other methods do nothing for that order.
 *
 * <p>The rules, decided by the product owner on 2026-12-21:
 *
 * <ul>
 *   <li>Points are spent at placement, in the order's transaction. What an order will earn is
 *       worked out then too, on what is paid after the loyalty discount, and kept with the order;
 *       later changes to the program do not change it.
 *   <li>The order module calls {@link #earn} when an online order is paid, or when a cash order is
 *       delivered or picked up. The signup bonus is paid with the member's first earning order.
 *   <li>Any refund, partial or full, and a cancel or abandonment, takes back everything the order
 *       earned, its signup bonus included. Spent points are given back on a cancel, an abandonment
 *       or a full refund, never on a partial refund.
 *   <li>A take-back never takes the balance below zero: what the balance cannot cover becomes
 *       points the member owes, which their next earnings pay back first.
 * </ul>
 */
public interface LoyaltyOrders {

  /**
   * Spends the member's points or reward on an order and records what the order will earn. Call it
   * inside the transaction that places the order, after the order row is written, so the points and
   * the order commit or roll back together. Unlike a quote, a choice that cannot be used is an
   * error, so the order is not placed with a discount it may not have.
   *
   * @param request the priced order and the customer's choice
   * @return what loyalty takes off the order and what it will earn; {@link Placed#none} for a
   *     guest, a member who left or a location where the program does not run
   * @throws dev.manish.dishpatch.shared.error.DomainException with a {@link LoyaltyErrorCode} (422)
   *     when the choice cannot be used, such as too few points or a sold-out reward, or a guest, a
   *     member who left or a program that is off was given a choice
   */
  Placed place(OrderLoyalty request);

  /**
   * Gives back what an order spent and forgets it, as if loyalty took no part in the order
   * (KAN-499). An order that earned already, because its handover was taken back, keeps what it
   * earned; {@link #cancel} is for one that is cancelled. Call it inside the transaction that
   * prices the order again.
   *
   * @param orderId the order
   * @return the points given back, zero when the order spent none
   */
  int withdraw(UUID orderId);

  /**
   * Keeps an order's points or reward on it once its dishes are others (KAN-499), without spending
   * them again. What the order will earn is worked out again too, unless it earned already. Nothing
   * is given back here: {@link #withdraw} does that.
   *
   * @param request the order as it is priced now; the customer's choice in it is not read
   * @return what the points or the reward take off now, or empty when the order uses none or they
   *     no longer fit it, such as points that would pay more of it than the program allows
   */
  Optional<Money> reprice(OrderLoyalty request);

  /**
   * Works out again what an order will earn, because staff took something off it that comes after
   * the points or the reward. An order that uses neither, or earned already, stays as it is.
   *
   * @param request the order as it is priced now, with a subtotal that is also less what staff took
   *     off; the customer's choice in it is not read
   */
  void repriceEarning(OrderLoyalty request);

  /**
   * Posts the points the order promised, pays the signup bonus with the member's first earning
   * order, pays back points the member owes from them, and refreshes their tier, in one
   * transaction.
   *
   * @param orderId the order
   * @return what was posted; {@link Earned#NONE} when the order earns nothing, already earned, was
   *     reversed, or the member has left the program
   */
  Earned earn(UUID orderId);

  /**
   * Takes back what a cancelled or abandoned order earned and gives back what it spent.
   *
   * @param orderId the order
   * @return what moved; {@link Reversed#NONE} when nothing is left to move
   */
  Reversed cancel(UUID orderId);

  /**
   * Takes back the share of what a refunded order earned that matches the share of its money that
   * went back, as Square does. Each row's share is rounded down, so the guest keeps a broken point.
   * An order that is refunded before it earned earns the rest only. A repeat takes nothing more.
   *
   * @param orderId the order
   * @param refundId the refund, which the reversal rows name as their cause
   * @param refundedShare the part of the order's total that all its refunds gave back so far, from
   *     0 to 1
   * @param giveBackSpent whether the points spent on the order go back too, once: after a full
   *     refund, but not after a payment that the guest's bank took back
   * @return what moved; {@link Reversed#NONE} when nothing is left to move
   */
  Reversed refund(UUID orderId, UUID refundId, BigDecimal refundedShare, boolean giveBackSpent);

  /**
   * An order being placed, priced by the order module.
   *
   * @param orderId the order, already written in the same transaction
   * @param customerId the signed-in customer, or {@code null} for a guest
   * @param locationId the location the order is for
   * @param zone the location's time zone, in which campaigns' days of the week are read
   * @param lines the order's lines, in the subtotal's currency
   * @param subtotalAfterCoupon the subtotal less the coupon, zero or more; tax, tip and fees left
   *     out
   * @param rewardId the reward the customer chose, or {@code null}
   * @param redeemPoints the points the customer chose to pay with; 0 for none
   */
  record OrderLoyalty(
      UUID orderId,
      UUID customerId,
      UUID locationId,
      ZoneId zone,
      List<PricedLine> lines,
      Money subtotalAfterCoupon,
      UUID rewardId,
      int redeemPoints) {

    /** Checks the parts and copies the lines. */
    public OrderLoyalty {
      Objects.requireNonNull(orderId, "orderId");
      Objects.requireNonNull(locationId, "locationId");
      Objects.requireNonNull(zone, "zone");
      Objects.requireNonNull(subtotalAfterCoupon, "subtotalAfterCoupon");
      lines = List.copyOf(lines);
    }
  }

  /**
   * What loyalty did to an order at placement.
   *
   * @param discount what the reward or points take off the subtotal after the coupon, rounded down
   *     to the cent; the order module applies it through the shared pricing
   * @param pointsSpent the points spent, zero when none
   * @param rewardId the reward bought, or {@code null}
   * @param earn what the order will earn once paid or completed, row by row; the signup bonus is
   *     not included
   */
  record Placed(Money discount, int pointsSpent, UUID rewardId, Earn earn) {

    /** Checks the parts. */
    public Placed {
      Objects.requireNonNull(discount, "discount");
      Objects.requireNonNull(earn, "earn");
    }

    /**
     * An order loyalty takes no part in.
     *
     * @param subtotalAfterCoupon the order's subtotal after the coupon, for its currency
     * @return nothing off, nothing spent, nothing to earn
     */
    public static Placed none(Money subtotalAfterCoupon) {
      return new Placed(
          Money.zero(subtotalAfterCoupon.currency()), 0, null, new Earn(0, List.of()));
    }
  }

  /**
   * What an order earned.
   *
   * @param pointsEarned the points posted, the signup bonus included
   * @param pointsRecovered the points owed paid back from them
   */
  record Earned(int pointsEarned, int pointsRecovered) {

    /** Nothing earned. */
    // skipcq: JAVA-W1035 a shared value of a record, not a class of constants
    public static final Earned NONE = new Earned(0, 0);
  }

  /**
   * What a cancel or refund moved.
   *
   * @param pointsTakenBack the earned points taken from the balance
   * @param pointsOwed the earned points the balance could not cover, now owed by the member
   * @param pointsRestored the spent points given back
   */
  record Reversed(int pointsTakenBack, int pointsOwed, int pointsRestored) {

    /** Nothing moved. */
    // skipcq: JAVA-W1035 a shared value of a record, not a class of constants
    public static final Reversed NONE = new Reversed(0, 0, 0);
  }
}

package dev.manish.dishpatch.loyalty;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * What a cart's loyalty side looks like before the order is placed (KAN-122): the member's points
 * and tier, the rewards they can use, how much they may pay with points, what their choice takes
 * off, and what the order would earn.
 *
 * <p>Loyalty may not read menus, carts or prices (ADR 0002), so the caller prices the cart and
 * passes the lines and the subtotal after the coupon. The order and cart module calls this from its
 * checkout quote; there is no loyalty HTTP endpoint for quotes. A quote has no side effects: it
 * never makes a member, spends points or counts a redemption, and a choice that cannot be used is
 * reported in {@link Selection#error()} rather than thrown, with the order priced without it.
 *
 * <p>Guests earn on the subtotal after the coupon with no tier, no first-order bonus and no
 * campaign that needs a tier; they cannot spend points. That is the least anyone in the program
 * earns, so a guest who signs in never gets fewer points than they were shown. A member who left
 * the program earns and spends nothing until they join again. A new member's welcome bonus is not
 * part of a quote.
 */
public interface LoyaltyQuotes {

  /**
   * Works out the loyalty side of a priced cart.
   *
   * @param request the cart, who is buying and what they chose
   * @return the quote
   */
  Quote quote(QuoteRequest request);

  /**
   * A priced cart.
   *
   * @param customerId the signed-in customer, or {@code null} for a guest
   * @param locationId the location the order is for
   * @param zone the location's time zone, in which campaigns' days of the week are read
   * @param lines the cart's lines, in the subtotal's currency
   * @param subtotalAfterCoupon the subtotal less the coupon, zero or more; tax, tip and fees left
   *     out
   * @param rewardId the reward the customer chose, or {@code null}
   * @param redeemPoints the points the customer chose to pay with; 0 for none
   */
  record QuoteRequest(
      UUID customerId,
      UUID locationId,
      ZoneId zone,
      List<PricedLine> lines,
      Money subtotalAfterCoupon,
      UUID rewardId,
      int redeemPoints) {

    /**
     * Checks the request and copies the lines.
     *
     * @throws IllegalArgumentException if a line's currency differs from the subtotal's
     */
    public QuoteRequest {
      Objects.requireNonNull(locationId, "locationId");
      Objects.requireNonNull(zone, "zone");
      Objects.requireNonNull(subtotalAfterCoupon, "subtotalAfterCoupon");
      lines = List.copyOf(lines);
      boolean oneCurrency =
          lines.stream()
              .allMatch(line -> line.basePrice().currency().equals(subtotalAfterCoupon.currency()));
      if (!oneCurrency) {
        throw new IllegalArgumentException("A cart is priced in one currency");
      }
    }
  }

  /**
   * One priced line of the cart.
   *
   * @param menuItemId the item
   * @param quantity how many, at least 1
   * @param basePrice one item's price without its modifiers, which is what a free-item reward takes
   *     off
   * @param lineTotal the line's price with its modifiers, for every unit
   */
  record PricedLine(UUID menuItemId, int quantity, Money basePrice, Money lineTotal) {

    /**
     * Checks the line.
     *
     * @throws IllegalArgumentException if the quantity is under 1, a price is negative or the
     *     prices are in two currencies
     */
    public PricedLine {
      Objects.requireNonNull(menuItemId, "menuItemId");
      if (quantity < 1
          || basePrice.isNegative()
          || lineTotal.isNegative()
          || !basePrice.currency().equals(lineTotal.currency())) {
        throw new IllegalArgumentException("A line needs a quantity of 1 or more and its prices");
      }
    }
  }

  /**
   * The loyalty side of a cart.
   *
   * @param enabled whether the program is on and runs at the location; when not, nothing else is
   *     filled in and the order earns nothing
   * @param member the signed-in customer's standing, or {@code null} for a guest or when the
   *     program is off
   * @param rewards the rewards a member may see for this cart, best placed first; empty for guests,
   *     members who left and when the program is off
   * @param payWithPoints how much the member may pay with points, or {@code null} when they cannot
   * @param selection what the customer's choice takes off, or {@code null} when they chose nothing
   * @param earn what the order would earn
   */
  record Quote(
      boolean enabled,
      MemberSummary member,
      List<RewardOption> rewards,
      PayWithPoints payWithPoints,
      Selection selection,
      Earn earn) {

    /** Copies the rewards. */
    public Quote {
      rewards = List.copyOf(rewards);
      Objects.requireNonNull(earn, "earn");
    }
  }

  /**
   * The signed-in customer's points and tier. A customer who never earned has a balance of zero and
   * is not made a member by a quote.
   *
   * @param balance the points they can spend
   * @param tierId their tier in force, or {@code null} for none or when tiers are off
   * @param tierName that tier's name, or {@code null}
   * @param earnMultiplier that tier's multiplier, or {@code null}
   * @param left whether they left the program, so earn and spend nothing
   * @param firstOrder whether the order would be their first since they have no other that counts
   */
  record MemberSummary(
      int balance,
      UUID tierId,
      String tierName,
      BigDecimal earnMultiplier,
      boolean left,
      boolean firstOrder) {}

  /**
   * A reward as a member sees it for this cart.
   *
   * @param id the reward
   * @param name what members see
   * @param description more for members, or {@code null}
   * @param imageUrl a picture, or {@code null}
   * @param type {@code FREE_ITEM}, {@code AMOUNT_OFF} or {@code PERCENT_OFF}
   * @param pointsCost the points it costs
   * @param available whether this cart can use it now
   * @param reason why not, or {@code null} when available
   * @param discount what it would take off this cart, zero when nothing
   */
  record RewardOption(
      UUID id,
      String name,
      String description,
      String imageUrl,
      String type,
      int pointsCost,
      boolean available,
      Unavailable reason,
      Money discount) {}

  /**
   * How much a member may pay with points on this cart.
   *
   * @param maxPoints the most points, a whole number of blocks; zero when under the minimum
   * @param maxDiscount what those points take off
   * @param redeemPoints the points in one block
   * @param redeemValue what one block takes off
   * @param minRedeemPoints the fewest points one redemption may use
   */
  record PayWithPoints(
      int maxPoints,
      Money maxDiscount,
      int redeemPoints,
      BigDecimal redeemValue,
      int minRedeemPoints) {}

  /**
   * What the customer chose and what it takes off.
   *
   * @param rewardId the reward chosen, or {@code null}
   * @param redeemPoints the points chosen; 0 when a reward was chosen
   * @param discount what it takes off; zero when it cannot be used
   * @param error why it cannot be used, or {@code null} when it can
   */
  record Selection(UUID rewardId, int redeemPoints, Money discount, Unavailable error) {}

  /**
   * What the order would earn, row by row.
   *
   * @param total all the points
   * @param rows the order's own points and each campaign's bonus
   */
  record Earn(int total, List<EarnRow> rows) {

    /** Copies the rows. */
    public Earn {
      rows = List.copyOf(rows);
    }
  }

  /**
   * One row of what the order would earn.
   *
   * @param kind {@code EARN} for the order's own points, {@code CAMPAIGN_BONUS} for a campaign's
   * @param points the points
   * @param campaignId the campaign that gives a bonus, or {@code null}
   * @param label what the member sees
   */
  record EarnRow(String kind, int points, UUID campaignId, String label) {}

  /** Why a reward or a choice of points cannot be used on this cart. */
  enum Unavailable {
    /** The program is off, or does not run at this location. */
    PROGRAM_OFF,
    /** Guests cannot spend points. */
    SIGN_IN_REQUIRED,
    /** The member left the program. */
    MEMBERSHIP_LEFT,
    /** A reward and points were both chosen; only one may be used on an order. */
    REWARD_AND_POINTS,
    /** No such reward. */
    REWARD_UNKNOWN,
    /** The reward is switched off, archived or outside its dates. */
    NOT_AVAILABLE,
    /** The reward is offered only at other locations. */
    WRONG_LOCATION,
    /** Every redemption of the reward is taken. */
    SOLD_OUT,
    /** The member's tier is under the reward's minimum. */
    TIER_REQUIRED,
    /** The member has used the reward as often as allowed. */
    MEMBER_LIMIT,
    /** The member's balance is too small. */
    NOT_ENOUGH_POINTS,
    /** The subtotal after the coupon is under the reward's minimum. */
    BELOW_MIN_SUBTOTAL,
    /** The reward would take nothing off this cart, such as a free item not in it. */
    NOTHING_TO_DISCOUNT,
    /** The program does not offer paying with points. */
    POINTS_DISABLED,
    /** The points are zero or less. */
    POINTS_NOT_POSITIVE,
    /** The points are not a whole number of blocks. */
    POINTS_NOT_IN_BLOCKS,
    /** The points are under the program's minimum. */
    POINTS_BELOW_MINIMUM,
    /** The points would pay more of the order than the program allows. */
    POINTS_OVER_LIMIT;

    /**
     * The error an order or a price quote with this choice is refused with.
     *
     * @return the code
     */
    public LoyaltyErrorCode errorCode() {
      return switch (this) {
        case PROGRAM_OFF -> LoyaltyErrorCode.LOYALTY_PROGRAM_OFF;
        case SIGN_IN_REQUIRED -> LoyaltyErrorCode.LOYALTY_SIGN_IN_REQUIRED;
        case MEMBERSHIP_LEFT -> LoyaltyErrorCode.LOYALTY_MEMBERSHIP_LEFT;
        case REWARD_AND_POINTS -> LoyaltyErrorCode.LOYALTY_REWARD_AND_POINTS;
        case NOT_ENOUGH_POINTS -> LoyaltyErrorCode.LOYALTY_INSUFFICIENT_POINTS;
        case POINTS_DISABLED -> LoyaltyErrorCode.LOYALTY_POINTS_DISABLED;
        case POINTS_NOT_POSITIVE -> LoyaltyErrorCode.LOYALTY_POINTS_NOT_POSITIVE;
        case POINTS_NOT_IN_BLOCKS -> LoyaltyErrorCode.LOYALTY_POINTS_NOT_IN_BLOCKS;
        case POINTS_BELOW_MINIMUM -> LoyaltyErrorCode.LOYALTY_POINTS_BELOW_MINIMUM;
        case POINTS_OVER_LIMIT -> LoyaltyErrorCode.LOYALTY_POINTS_OVER_LIMIT;
        case REWARD_UNKNOWN,
            NOT_AVAILABLE,
            WRONG_LOCATION,
            SOLD_OUT,
            TIER_REQUIRED,
            MEMBER_LIMIT,
            BELOW_MIN_SUBTOTAL,
            NOTHING_TO_DISCOUNT ->
            LoyaltyErrorCode.LOYALTY_REWARD_UNAVAILABLE;
      };
    }
  }
}

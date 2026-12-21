package dev.manish.dishpatch.loyalty.domain;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * A catalog reward as the rules see it: whether a member may buy it with points and what it takes
 * off an order. Pure.
 *
 * <p>Rounding: the discount is worked out at full precision, capped, and then rounded down to the
 * currency's smallest unit, so a reward never takes off more than it states. It is never more than
 * the subtotal after the coupon.
 *
 * @param id the reward's id
 * @param name what members see
 * @param type what it gives
 * @param pointsCost the points it costs, at least 1
 * @param menuItemId for {@link Type#FREE_ITEM}, the item given; otherwise {@code null}
 * @param amountOff for {@link Type#AMOUNT_OFF}, the amount taken off; otherwise {@code null}
 * @param percentOff for {@link Type#PERCENT_OFF}, the share taken off, 1 to 100; otherwise {@code
 *     null}
 * @param maxDiscount for {@link Type#PERCENT_OFF}, the most it takes off, or {@code null}
 * @param minSubtotal the subtotal after the coupon an order needs, or {@code null}
 * @param minTier the tier a member needs, or {@code null} for none
 * @param locationIds the locations it is offered at; empty for every location
 * @param startsAt when it is first offered, or {@code null}
 * @param endsAt when it stops being offered, exclusive, or {@code null}
 * @param maxRedemptions how many times it can be bought in all, or {@code null} for no cap
 * @param maxPerMember how many times one member can buy it, or {@code null} for no cap
 * @param active whether staff have it switched on
 * @param archived whether it is archived
 */
public record Reward(
    UUID id,
    String name,
    Type type,
    int pointsCost,
    UUID menuItemId,
    BigDecimal amountOff,
    Integer percentOff,
    BigDecimal maxDiscount,
    BigDecimal minSubtotal,
    Tier minTier,
    Set<UUID> locationIds,
    Instant startsAt,
    Instant endsAt,
    Integer maxRedemptions,
    Integer maxPerMember,
    boolean active,
    boolean archived) {

  /**
   * Checks that the reward has the value its type needs, and copies the locations.
   *
   * @throws IllegalArgumentException if the cost is under 1 or the terms do not fit the type
   */
  public Reward {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(type, "type");
    locationIds = Set.copyOf(locationIds);
    boolean fits =
        switch (type) {
          case FREE_ITEM -> menuItemId != null && amountOff == null && percentOff == null;
          case AMOUNT_OFF -> amountOff != null && amountOff.signum() > 0 && percentOff == null;
          case PERCENT_OFF -> percentOff != null && percentOff >= 1 && percentOff <= 100;
        };
    if (pointsCost < 1 || !fits) {
      throw new IllegalArgumentException(
          "A %s reward needs a cost of 1 or more and the terms of its type".formatted(type));
    }
  }

  /**
   * Finds the first reason a member may not buy the reward, checked in the order of {@link
   * Refusal}.
   *
   * @param check the member and the moment
   * @return the reason, or empty when the member may buy it
   */
  public Optional<Refusal> refusal(Check check) {
    Refusal refusal = null;
    if (!availableAt(check.now())) {
      refusal = Refusal.NOT_AVAILABLE;
    } else if (!locationIds.isEmpty()
        && check.locationId().filter(id -> !locationIds.contains(id)).isPresent()) {
      refusal = Refusal.WRONG_LOCATION;
    } else if (maxRedemptions != null && check.redemptions() >= maxRedemptions) {
      refusal = Refusal.SOLD_OUT;
    } else if (!Tier.meets(minTier, check.memberTier(), check.tiersEnabled())) {
      refusal = Refusal.TIER_REQUIRED;
    } else if (maxPerMember != null && check.memberRedemptions() >= maxPerMember) {
      refusal = Refusal.MEMBER_LIMIT;
    } else if (check.balance() < pointsCost) {
      refusal = Refusal.NOT_ENOUGH_POINTS;
    }
    return Optional.ofNullable(refusal);
  }

  /**
   * Finds the reason an order cannot use the reward: a subtotal under the minimum, or nothing for
   * it to take off, such as a free item that is not in the order.
   *
   * @param order the order
   * @return the reason, or empty when the order can use it
   */
  public Optional<Refusal> orderRefusal(OrderSnapshot order) {
    if (minSubtotal != null && order.subtotalAfterCoupon().amount().compareTo(minSubtotal) < 0) {
      return Optional.of(Refusal.BELOW_MIN_SUBTOTAL);
    }
    if (discount(order).amount().signum() == 0) {
      return Optional.of(Refusal.NOTHING_TO_DISCOUNT);
    }
    return Optional.empty();
  }

  /**
   * What the reward takes off an order: one unit of the free item at the base price of its cheapest
   * line (its modifiers are still charged), the amount off, or the percent of the subtotal after
   * the coupon capped by the maximum; never more than that subtotal, rounded down.
   *
   * @param order the order
   * @return the discount, zero or more
   */
  public Money discount(OrderSnapshot order) {
    Money base = order.subtotalAfterCoupon();
    BigDecimal amount =
        switch (type) {
          case FREE_ITEM ->
              order.lines().stream()
                  .filter(line -> line.menuItemId().equals(menuItemId))
                  .map(line -> line.basePrice().amount())
                  .min(BigDecimal::compareTo)
                  .orElse(BigDecimal.ZERO);
          case AMOUNT_OFF -> amountOff;
          case PERCENT_OFF -> {
            BigDecimal share =
                base.amount().multiply(BigDecimal.valueOf(percentOff)).movePointLeft(2);
            yield maxDiscount == null ? share : share.min(maxDiscount);
          }
        };
    BigDecimal capped = amount.min(base.amount());
    return new Money(
        capped.setScale(base.currency().getDefaultFractionDigits(), RoundingMode.DOWN),
        base.currency());
  }

  /**
   * Where the reward stands at a time, as staff see it, checked in this order: archived, expired,
   * sold out, paused, scheduled, then active.
   *
   * @param now the time
   * @param redemptions the reward's redemptions that were not reversed, by every member
   * @return the status
   */
  public Status status(Instant now, long redemptions) {
    Status status = Status.ACTIVE;
    if (archived) {
      status = Status.ARCHIVED;
    } else if (endsAt != null && !now.isBefore(endsAt)) {
      status = Status.EXPIRED;
    } else if (maxRedemptions != null && redemptions >= maxRedemptions) {
      status = Status.SOLD_OUT;
    } else if (!active) {
      status = Status.PAUSED;
    } else if (startsAt != null && now.isBefore(startsAt)) {
      status = Status.SCHEDULED;
    }
    return status;
  }

  private boolean availableAt(Instant now) {
    return active
        && !archived
        && (startsAt == null || !now.isBefore(startsAt))
        && (endsAt == null || now.isBefore(endsAt));
  }

  /** What a reward gives. */
  public enum Type {
    /** One unit of an item free. */
    FREE_ITEM,
    /** A fixed amount off. */
    AMOUNT_OFF,
    /** A share of the subtotal after the coupon off. */
    PERCENT_OFF
  }

  /** Where a reward stands, as staff see it. */
  public enum Status {
    /** Offered now. */
    ACTIVE,
    /** Switched off by staff. */
    PAUSED,
    /** Switched on but not offered yet. */
    SCHEDULED,
    /** Past its end. */
    EXPIRED,
    /** Every redemption is taken. */
    SOLD_OUT,
    /** Archived. */
    ARCHIVED
  }

  /**
   * Why a member cannot use a reward, in the order checked. Hidden reasons keep the reward out of
   * the member's list; the others show it with the reason.
   */
  public enum Refusal {
    /** Switched off, archived, or outside its dates. */
    NOT_AVAILABLE(true),
    /**
     * Offered only at other locations. When no location is known, such as a member browsing the
     * catalog, the reward is listed: legacy hid every reward limited to some locations then.
     */
    WRONG_LOCATION(true),
    /** Every redemption is taken. */
    SOLD_OUT(true),
    /** The member's tier is under the reward's minimum. */
    TIER_REQUIRED(false),
    /** The member has bought it as many times as allowed. */
    MEMBER_LIMIT(false),
    /** The member's balance is under the cost. */
    NOT_ENOUGH_POINTS(false),
    /** The order's subtotal after the coupon is under the reward's minimum. */
    BELOW_MIN_SUBTOTAL(false),
    /** The reward would take nothing off this order. */
    NOTHING_TO_DISCOUNT(false);

    private final boolean hidden;

    /** Binds each reason to whether it hides the reward. */
    Refusal(boolean hidden) {
      this.hidden = hidden;
    }

    /**
     * Whether the reward is left out of the member's list for this reason.
     *
     * @return true when hidden
     */
    public boolean hidden() {
      return hidden;
    }
  }

  /**
   * The member and the moment a reward is checked for.
   *
   * @param now the time of the check
   * @param locationId the location the member is ordering from, or empty when unknown, which skips
   *     the location check
   * @param redemptions the reward's redemptions that were not reversed, by every member
   * @param memberRedemptions this member's redemptions of it that were not reversed
   * @param balance the member's balance
   * @param memberTier the member's tier in force, or empty for none
   * @param tiersEnabled whether tiers apply
   */
  public record Check(
      Instant now,
      Optional<UUID> locationId,
      int redemptions,
      int memberRedemptions,
      int balance,
      Optional<Tier> memberTier,
      boolean tiersEnabled) {}
}

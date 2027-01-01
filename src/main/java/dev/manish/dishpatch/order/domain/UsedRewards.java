package dev.manish.dishpatch.order.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.math.BigDecimal;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * What a coupon and points or a reward took off an order that staff took (KAN-499), as parts of its
 * discount. The coupon and loyalty modules keep the uses and the points; this is what the order is
 * priced with.
 *
 * @param couponDiscount what its coupon takes off, or {@code null} for none
 * @param loyaltyDiscount what points or a reward take off, or {@code null} for none
 * @param points the points spent, or {@code null} for none
 * @param reward what the reward is called that they bought, or {@code null} when points pay
 */
@Embeddable
public record UsedRewards(
    @Column(name = "coupon_discount") @Nullable BigDecimal couponDiscount,
    @Column(name = "loyalty_discount") @Nullable BigDecimal loyaltyDiscount,
    @Column(name = "loyalty_points") @Nullable Integer points,
    @Column(name = "loyalty_reward") @Nullable String reward) {

  /** Nothing used. */
  public static final UsedRewards NONE = new UsedRewards(null, null, null, null);

  /**
   * With another coupon.
   *
   * @param off what it takes off, or {@code null} for no coupon
   * @return both parts
   */
  public UsedRewards withCoupon(@Nullable BigDecimal off) {
    return new UsedRewards(off, loyaltyDiscount, points, reward);
  }

  /**
   * With other points.
   *
   * @param off what they take off
   * @param spent how many
   * @param bought the reward's name, or {@code null} when points pay
   * @return both parts
   */
  public UsedRewards withPoints(BigDecimal off, int spent, @Nullable String bought) {
    return new UsedRewards(couponDiscount, off, spent, bought);
  }

  /**
   * Without points.
   *
   * @return the coupon alone
   */
  public UsedRewards withoutPoints() {
    return new UsedRewards(couponDiscount, null, null, null);
  }

  /**
   * All that comes off.
   *
   * @return the sum, zero for nothing
   */
  public BigDecimal total() {
    return Stream.of(couponDiscount, loyaltyDiscount)
        .filter(part -> part != null)
        .reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  /**
   * Whether anything is used.
   *
   * @return false for nothing, also when it takes nothing off
   */
  public boolean any() {
    return couponDiscount != null || loyaltyDiscount != null;
  }
}

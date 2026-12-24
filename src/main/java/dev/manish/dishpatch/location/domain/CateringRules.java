package dev.manish.dishpatch.location.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.math.BigDecimal;

/**
 * What a location accepts as a catering order (KAN-302).
 *
 * @param enabled whether it takes catering orders at all
 * @param minNoticeDays how many days before its date an order must be placed; 0 for the same day
 * @param daysAhead how many days ahead an order may be placed
 * @param preparationMinutes how long before its time the kitchen starts an order
 * @param minOrderAmount the smallest food subtotal
 * @param maxOrderAmount the largest food subtotal, or null for no limit
 * @param maxOrdersPerDay the most orders for one date, or null for no limit
 */
@Embeddable
public record CateringRules(
    @Column(nullable = false) boolean enabled,
    @Column(nullable = false) int minNoticeDays,
    @Column(nullable = false) int daysAhead,
    @Column(nullable = false) int preparationMinutes,
    @Column(nullable = false) BigDecimal minOrderAmount,
    BigDecimal maxOrderAmount,
    Integer maxOrdersPerDay) {

  /**
   * Off, a day's notice, two weeks ahead, two hours in the kitchen: what a location starts with.
   */
  public static final CateringRules DEFAULT =
      new CateringRules(false, 1, 14, 120, BigDecimal.ZERO.setScale(2), null, null);
}

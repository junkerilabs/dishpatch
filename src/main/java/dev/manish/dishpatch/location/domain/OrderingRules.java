package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.pricing.Fulfillment;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Objects;

/**
 * The numbers pricing and checkout read from a location. They are typed columns rather than part of
 * {@link LocationSettings}, so the database checks every amount and rate. Amounts are in the
 * location's currency; an optional pickup or delivery value, when set, replaces the general one for
 * that kind of order.
 *
 * @param taxRate the tax rate as a fraction, such as {@code 0.08875}
 * @param restaurantFee the fee added to every order
 * @param deliveryFee the default fee for a delivery order; a delivery zone may set its own
 * @param minOrderAmount the smallest subtotal taken
 * @param pickupMinOrderAmount the smallest subtotal for pickup, or null to use the general one
 * @param deliveryMinOrderAmount the smallest subtotal for delivery, or null to use the general one
 * @param preparationMinutes how long an order usually takes to prepare
 * @param pickupPreparationMinutes preparation time for pickup, or null to use the general one
 * @param deliveryPreparationMinutes preparation time for delivery, or null to use the general one
 * @param lastOrderBufferMinutes how long before closing the location stops taking orders
 * @param acceptsPickup whether customers may collect orders
 * @param acceptsDelivery whether the location delivers
 */
@Embeddable
public record OrderingRules(
    @Column(nullable = false) BigDecimal taxRate,
    @Column(nullable = false) BigDecimal restaurantFee,
    @Column(nullable = false) BigDecimal deliveryFee,
    @Column(nullable = false) BigDecimal minOrderAmount,
    BigDecimal pickupMinOrderAmount,
    BigDecimal deliveryMinOrderAmount,
    @Column(nullable = false) int preparationMinutes,
    Integer pickupPreparationMinutes,
    Integer deliveryPreparationMinutes,
    @Column(nullable = false) int lastOrderBufferMinutes,
    @Column(nullable = false) boolean acceptsPickup,
    @Column(nullable = false) boolean acceptsDelivery) {

  /** The last order buffer when nothing else is set, kept from the legacy default. */
  public static final int DEFAULT_LAST_ORDER_BUFFER_MINUTES = 30;

  /** Checks the required amounts are present. */
  public OrderingRules {
    Objects.requireNonNull(taxRate, "taxRate");
    Objects.requireNonNull(restaurantFee, "restaurantFee");
    Objects.requireNonNull(deliveryFee, "deliveryFee");
    Objects.requireNonNull(minOrderAmount, "minOrderAmount");
  }

  /**
   * The rules of a new location: no tax, fees or minimum yet, a 30 minute preparation time and last
   * order buffer, and pickup only until delivery is set up.
   *
   * @return the starting rules
   */
  public static OrderingRules defaults() {
    BigDecimal zero = new BigDecimal("0.00");
    return new OrderingRules(
        new BigDecimal("0.00000"),
        zero,
        zero,
        zero,
        null,
        null,
        30,
        null,
        null,
        DEFAULT_LAST_ORDER_BUFFER_MINUTES,
        true,
        false);
  }

  /**
   * How long an order takes to prepare: the fulfillment's own time when set, otherwise the general
   * one. An order to eat in takes as long as one to pick up.
   *
   * @param fulfillment pickup, delivery or for here
   * @return the preparation time
   */
  public Duration preparation(Fulfillment fulfillment) {
    Integer own =
        fulfillment == Fulfillment.DELIVERY ? deliveryPreparationMinutes : pickupPreparationMinutes;
    return Duration.ofMinutes(Objects.requireNonNullElse(own, preparationMinutes));
  }

  /**
   * Whether the location's customers may place orders of a kind. Only staff take an order to eat in
   * (KAN-366).
   *
   * @param fulfillment pickup, delivery or for here
   * @return true when it does
   */
  public boolean offers(Fulfillment fulfillment) {
    return switch (fulfillment) {
      case PICKUP -> acceptsPickup;
      case DELIVERY -> acceptsDelivery;
      case FOR_HERE -> false;
    };
  }
}

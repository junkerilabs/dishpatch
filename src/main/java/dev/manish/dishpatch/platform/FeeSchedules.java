package dev.manish.dishpatch.platform;

import dev.manish.dishpatch.pricing.DishpatchFee;
import dev.manish.dishpatch.pricing.ProcessingFee;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The fee settings in effect at a time (KAN-216), for the modules that price orders. Every amount
 * comes from configuration with an effective date, never from the code.
 */
public interface FeeSchedules {

  /** Stripe's name for card payments, the method online orders pay with. */
  String CARD = "card";

  /**
   * The Dishpatch fee of the tier covering an order: the tier in effect whose threshold is the
   * highest at or below the food subtotal. Below the lowest threshold the fee is zero.
   *
   * @param foodSubtotal the food subtotal after discounts, before tax, tip, delivery and customer
   *     fees
   * @param at when the order is priced
   * @return the Dishpatch fee, in the subtotal's currency
   * @throws DomainException with {@link PlatformFeeErrorCode#FEES_NOT_CONFIGURED} when no tier has
   *     started for the currency
   */
  Money tierFee(Money foodSubtotal, Instant at);

  /**
   * The Dishpatch fee of the tier covering an order at one location (KAN-237): the location's own
   * tier table when an operator gave it one in effect, otherwise the platform default.
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   * @param foodSubtotal the food subtotal after discounts
   * @param at when the order is priced
   * @return the Dishpatch fee, in the subtotal's currency
   * @throws DomainException with {@link PlatformFeeErrorCode#FEES_NOT_CONFIGURED} when no tier has
   *     started for the currency
   */
  Money tierFee(UUID tenantId, UUID locationId, Money foodSubtotal, Instant at);

  /**
   * The Dishpatch fee policy for an order (KAN-218): no fee on cash or zero-total orders, which
   * have no card charge, and otherwise the tier's fee. The location module turns it off for a
   * monthly plan that waives it (KAN-233).
   *
   * @param foodSubtotal the food subtotal after discounts
   * @param baseTotal the total before the service fee
   * @param card whether the customer pays online by card
   * @param at when the order is priced
   * @return the fee, or no fee with the reason
   * @throws DomainException with {@link PlatformFeeErrorCode#FEES_NOT_CONFIGURED} when a card order
   *     needs a tier and none has started for the currency
   */
  default DishpatchFee dishpatchFee(Money foodSubtotal, Money baseTotal, boolean card, Instant at) {
    return noFee(baseTotal, card).orElseGet(() -> DishpatchFee.of(tierFee(foodSubtotal, at)));
  }

  /**
   * The Dishpatch fee policy for an order at one location: as {@link #dishpatchFee(Money, Money,
   * boolean, Instant)}, with the location's own tiers when it has them (KAN-237).
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   * @param foodSubtotal the food subtotal after discounts
   * @param baseTotal the total before the service fee
   * @param card whether the customer pays online by card
   * @param at when the order is priced
   * @return the fee, or no fee with the reason
   */
  default DishpatchFee dishpatchFee(
      UUID tenantId,
      UUID locationId,
      Money foodSubtotal,
      Money baseTotal,
      boolean card,
      Instant at) {
    Objects.requireNonNull(tenantId, "tenantId");
    Objects.requireNonNull(locationId, "locationId");
    return noFee(baseTotal, card)
        .orElseGet(() -> DishpatchFee.of(tierFee(tenantId, locationId, foodSubtotal, at)));
  }

  /** No Dishpatch fee, with its reason, for an order not paid by card or with nothing to pay. */
  private static Optional<DishpatchFee> noFee(Money baseTotal, boolean card) {
    Money zero = Money.zero(baseTotal.currency());
    if (!card) {
      return Optional.of(DishpatchFee.none(DishpatchFee.NoFee.CASH, zero));
    }
    if (baseTotal.amount().signum() == 0) {
      return Optional.of(DishpatchFee.none(DishpatchFee.NoFee.ZERO_TOTAL, zero));
    }
    return Optional.empty();
  }

  /**
   * The tier table in effect for a location (KAN-237), lowest threshold first: its own when an
   * operator gave it one, otherwise the platform default.
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   * @param currency the location's currency
   * @param at the time
   * @return the tiers, and whether they are the location's own; no tiers when none has started
   */
  FeeTiers dishpatchFeeTiers(UUID tenantId, UUID locationId, Currency currency, Instant at);

  /**
   * The processing rate in effect for a payment at a location: its own rate for the method, then
   * its own rate, then the platform's for the method, then the platform default.
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   * @param paymentMethod the payment method, such as {@code card}
   * @param currency the payment's currency
   * @param at when the order is priced
   * @return the rate and fixed fee
   * @throws DomainException with {@link PlatformFeeErrorCode#FEES_NOT_CONFIGURED} when no rate has
   *     started for the currency
   */
  ProcessingFee processingFee(
      UUID tenantId, UUID locationId, String paymentMethod, Currency currency, Instant at);

  /**
   * One tier of a Dishpatch fee table.
   *
   * @param foodSubtotalFrom the lowest food subtotal the tier covers
   * @param dishpatchFee the Dishpatch fee for those orders
   */
  record FeeTier(Money foodSubtotalFrom, Money dishpatchFee) {}

  /**
   * The tier table in effect for a location.
   *
   * @param locationOwn whether an operator set these tiers for the location, rather than the
   *     platform default applying
   * @param tiers the tiers, lowest threshold first; above the top tier its fee applies
   */
  record FeeTiers(boolean locationOwn, List<FeeTier> tiers) {}
}

package dev.manish.dishpatch.platform;

import dev.manish.dishpatch.pricing.DishpatchFee;
import dev.manish.dishpatch.pricing.ProcessingFee;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.Instant;
import java.util.Currency;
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
   * The Dishpatch fee policy for an order (KAN-218): no fee on cash or zero-total orders, which
   * have no card charge, and otherwise the tier's fee. A monthly plan that waives the fee joins
   * here later (KAN-233).
   *
   * @param foodSubtotal the food subtotal after discounts
   * @param baseTotal the total before the online ordering fee
   * @param card whether the customer pays online by card
   * @param at when the order is priced
   * @return the fee, or no fee with the reason
   * @throws DomainException with {@link PlatformFeeErrorCode#FEES_NOT_CONFIGURED} when a card order
   *     needs a tier and none has started for the currency
   */
  default DishpatchFee dishpatchFee(Money foodSubtotal, Money baseTotal, boolean card, Instant at) {
    Money zero = Money.zero(baseTotal.currency());
    if (!card) {
      return DishpatchFee.none(DishpatchFee.NoFee.CASH, zero);
    }
    if (baseTotal.amount().signum() == 0) {
      return DishpatchFee.none(DishpatchFee.NoFee.ZERO_TOTAL, zero);
    }
    return DishpatchFee.of(tierFee(foodSubtotal, at));
  }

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
}

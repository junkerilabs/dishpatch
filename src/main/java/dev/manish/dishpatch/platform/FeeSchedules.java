package dev.manish.dishpatch.platform;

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

  /**
   * The Dishpatch fee for an order: the tier in effect whose threshold is the highest at or below
   * the food subtotal. Below the lowest threshold the fee is zero.
   *
   * @param foodSubtotal the food subtotal after discounts, before tax, tip, delivery and customer
   *     fees
   * @param at when the order is priced
   * @return the Dishpatch fee, in the subtotal's currency
   * @throws DomainException with {@link PlatformFeeErrorCode#FEES_NOT_CONFIGURED} when no tier has
   *     started for the currency
   */
  Money dishpatchFee(Money foodSubtotal, Instant at);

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

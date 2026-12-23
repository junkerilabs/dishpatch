package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;

/**
 * Works out an order's service fee and the Dishpatch fee sent to Stripe as the application fee
 * (KAN-218), after {@link OrderPricing} has priced everything else. It is stateless and does all
 * money math in whole minor units; the processing rate and fixed fee always come from
 * configuration.
 *
 * <p>The card processor's fee on a charge is the rate times the charge, rounded half up to the cent
 * as Stripe rounds it, plus the fixed fee. Per fee payer:
 *
 * <ol>
 *   <li>{@link FeePayer#RESTAURANT}: no service fee.
 *   <li>{@link FeePayer#CUSTOMER_PLATFORM_FEE}: the service fee is the Dishpatch fee.
 *   <li>{@link FeePayer#CUSTOMER_SERVICE_FEE_AND_SURCHARGE}: the service fee is the Dishpatch fee,
 *       and a credit card adds its {@link CreditCardSurcharge} as a separate line (KAN-238).
 * </ol>
 *
 * <p>The Dishpatch fee is capped so the restaurant's estimated share never goes below zero, and it
 * stays below the charge, as Stripe requires of an application fee.
 */
public final class ServiceFees {

  private ServiceFees() {}

  /**
   * Works out the fees for one order.
   *
   * @param payer who pays the fees at the order's location
   * @param dishpatchFee the Dishpatch fee the location's policy answers, which may be zero
   * @param processing the processing rate and fixed fee in effect
   * @param baseTotal food after discounts plus tax, tip, delivery and the location's service fee,
   *     before the service fee
   * @return the fees and the values the order keeps as its snapshot
   * @throws IllegalArgumentException if the amounts are in different currencies or the base total
   *     is negative
   */
  public static FeeBreakdown calculate(
      FeePayer payer, DishpatchFee dishpatchFee, ProcessingFee processing, Money baseTotal) {
    return calculate(payer, dishpatchFee, processing, baseTotal, null);
  }

  /**
   * Works out the fees for one order paid by card, with the card's credit card surcharge.
   *
   * @param payer who pays the fees at the order's location
   * @param dishpatchFee the Dishpatch fee the location's policy answers, which may be zero
   * @param processing the processing rate and fixed fee in effect
   * @param baseTotal food after discounts plus tax, tip, delivery and the location's service fee,
   *     before the service fee
   * @param surcharge the card's surcharge, which only option 3 adds to the charge; null for none
   * @return the fees and the values the order keeps as its snapshot
   * @throws IllegalArgumentException if the amounts are in different currencies or the base total
   *     is negative
   */
  public static FeeBreakdown calculate(
      FeePayer payer,
      DishpatchFee dishpatchFee,
      ProcessingFee processing,
      Money baseTotal,
      CreditCardSurcharge surcharge) {
    Objects.requireNonNull(payer, "payer");
    Currency currency = baseTotal.currency();
    if (!dishpatchFee.amount().currency().equals(currency)
        || !processing.fixedFee().currency().equals(currency)) {
      throw new IllegalArgumentException("Fees must be in the order's currency");
    }
    if (baseTotal.isNegative()) {
      throw new IllegalArgumentException("The base total cannot be negative");
    }
    long base = cents(baseTotal);
    Money zero = Money.zero(currency);
    CreditCardSurcharge applied =
        payer == FeePayer.CUSTOMER_SERVICE_FEE_AND_SURCHARGE && surcharge != null && base > 0
            ? surcharge
            : null;
    if (applied != null && !applied.amount().currency().equals(currency)) {
      throw new IllegalArgumentException("Fees must be in the order's currency");
    }
    long added = applied == null ? 0 : cents(applied.amount());
    boolean charged =
        base > 0 && dishpatchFee.noFee().map(DishpatchFee.NoFee::charged).orElse(true);
    Rate rate = new Rate(processing.rate(), cents(processing.fixedFee()));
    if (!charged) {
      // No Dishpatch fee, but a credit card surcharge still means a card charge to estimate.
      long processorFee = applied == null ? 0 : rate.on(base + added);
      return breakdown(
          payer, dishpatchFee, processing, baseTotal, applied, zero, 0, 0, processorFee);
    }
    long fee = cents(dishpatchFee.amount());
    long online = payer == FeePayer.RESTAURANT ? 0 : fee;
    while (fee > 0 && restaurantShare(base + online + added, fee, rate) < 0) {
      fee = Math.max(0, fee + restaurantShare(base + online + added, fee, rate));
      online = payer == FeePayer.RESTAURANT ? 0 : fee;
    }
    long charge = base + online + added;
    fee = Math.min(fee, Math.max(0, charge - 1));
    return breakdown(
        payer, dishpatchFee, processing, baseTotal, applied, zero, online, fee, rate.on(charge));
  }

  private static long restaurantShare(long charge, long fee, Rate rate) {
    return charge - rate.on(charge) - fee;
  }

  private static FeeBreakdown breakdown(
      FeePayer payer,
      DishpatchFee policy,
      ProcessingFee processing,
      Money baseTotal,
      CreditCardSurcharge surcharge,
      Money zero,
      long online,
      long fee,
      long processorFee) {
    Currency currency = baseTotal.currency();
    return new FeeBreakdown(
        payer,
        money(online, currency),
        money(fee, currency),
        policy.noFee(),
        processing,
        baseTotal,
        money(processorFee, currency),
        surcharge == null ? zero : surcharge.amount(),
        Optional.ofNullable(surcharge));
  }

  private static long cents(Money money) {
    return money
        .amount()
        .movePointRight(money.currency().getDefaultFractionDigits())
        .longValueExact();
  }

  private static Money money(long minorUnits, Currency currency) {
    return new Money(BigDecimal.valueOf(minorUnits, currency.getDefaultFractionDigits()), currency);
  }

  /** The processor's percentage and fixed fee in minor units. */
  private record Rate(BigDecimal percent, long fixed) {

    /** The processor's fee on a charge: the percentage rounded half up, plus the fixed fee. */
    long on(long charge) {
      return percent
              .multiply(BigDecimal.valueOf(charge))
              .setScale(0, RoundingMode.HALF_UP)
              .longValueExact()
          + fixed;
    }
  }
}

package dev.manish.dishpatch.pricing;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;

/**
 * Works out an order's online ordering fee and the Dishpatch fee sent to Stripe as the application
 * fee (KAN-218), after {@link OrderPricing} has priced everything else. It is stateless and does
 * all money math in whole minor units; the processing rate and fixed fee always come from
 * configuration.
 *
 * <p>The card processor's fee on a charge is the rate times the charge, rounded half up to the cent
 * as Stripe rounds it, plus the fixed fee. Per fee payer:
 *
 * <ol>
 *   <li>{@link FeePayer#RESTAURANT}: no online ordering fee.
 *   <li>{@link FeePayer#CUSTOMER_PLATFORM_FEE}: the online ordering fee is the Dishpatch fee.
 *   <li>{@link FeePayer#CUSTOMER_ALL}: the online ordering fee is the smallest whole-cent amount
 *       that, after the processor's fee on the whole charge and the Dishpatch fee, leaves the
 *       restaurant the base total ($2.53 on a $40.00 order with a $1.00 fee at 2.9% + 30 cents).
 * </ol>
 *
 * <p>The Dishpatch fee is capped so the restaurant's estimated share never goes below zero, and it
 * stays below the charge, as Stripe requires of an application fee.
 */
public final class OnlineOrderingFees {

  private OnlineOrderingFees() {}

  /**
   * Works out the fees for one order.
   *
   * @param payer who pays the fees at the order's location
   * @param dishpatchFee the Dishpatch fee the location's policy answers, which may be zero
   * @param processing the processing rate and fixed fee in effect
   * @param baseTotal food after discounts plus tax, tip, delivery and the location's service fee,
   *     before the online ordering fee
   * @return the fees and the values the order keeps as its snapshot
   * @throws IllegalArgumentException if the amounts are in different currencies or the base total
   *     is negative
   */
  public static FeeBreakdown calculate(
      FeePayer payer, DishpatchFee dishpatchFee, ProcessingFee processing, Money baseTotal) {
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
    boolean charged =
        base > 0 && dishpatchFee.noFee().map(DishpatchFee.NoFee::charged).orElse(true);
    if (!charged) {
      return breakdown(payer, dishpatchFee, processing, baseTotal, 0, 0, 0);
    }
    Rate rate = new Rate(processing.rate(), cents(processing.fixedFee()));
    long fee = cents(dishpatchFee.amount());
    long online = onlineFee(payer, fee, base, rate);
    while (fee > 0 && restaurantShare(base + online, fee, rate) < 0) {
      fee = Math.max(0, fee + restaurantShare(base + online, fee, rate));
      online = onlineFee(payer, fee, base, rate);
    }
    long charge = base + online;
    fee = Math.min(fee, Math.max(0, charge - 1));
    return breakdown(payer, dishpatchFee, processing, baseTotal, online, fee, rate.on(charge));
  }

  private static long onlineFee(FeePayer payer, long fee, long base, Rate rate) {
    return switch (payer) {
      case RESTAURANT -> 0;
      case CUSTOMER_PLATFORM_FEE -> fee;
      case CUSTOMER_ALL -> grossUp(fee, base, rate);
    };
  }

  /**
   * The smallest fee that covers the Dishpatch fee and the processor's fee on the whole charge. The
   * real-number answer, rounded up, always covers; the processor rounds half up, so at most a step
   * or two down can still cover.
   */
  private static long grossUp(long fee, long base, Rate rate) {
    BigDecimal exact =
        BigDecimal.valueOf(fee + rate.fixed())
            .add(rate.percent().multiply(BigDecimal.valueOf(base)))
            .divide(BigDecimal.ONE.subtract(rate.percent()), 0, RoundingMode.CEILING);
    long online = exact.longValueExact();
    while (!covers(online, fee, base, rate)) {
      online++;
    }
    while (online > 0 && covers(online - 1, fee, base, rate)) {
      online--;
    }
    return online;
  }

  private static boolean covers(long online, long fee, long base, Rate rate) {
    return online - rate.on(base + online) >= fee;
  }

  private static long restaurantShare(long charge, long fee, Rate rate) {
    return charge - rate.on(charge) - fee;
  }

  private static FeeBreakdown breakdown(
      FeePayer payer,
      DishpatchFee policy,
      ProcessingFee processing,
      Money baseTotal,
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
        money(processorFee, currency));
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

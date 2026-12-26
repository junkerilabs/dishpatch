package dev.manish.dishpatch.platform.domain;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * What the processor charged for one location's card payments of one day, against what the orders
 * estimated (KAN-235). The three amounts cover the payments whose actual fee has arrived, so the
 * difference is always the actual fee less the estimate.
 *
 * @param location the location
 * @param day the day in the location's time zone
 * @param currency the amounts' currency code
 * @param orders orders paid by card
 * @param waitingOrders how many of them still wait for their actual fee
 * @param estimatedFee what the orders estimated
 * @param actualFee what Stripe charged
 * @param difference the actual fee less the estimate; positive when Stripe charged more
 */
public record ProcessingFeeDay(
    ReportedLocation location,
    LocalDate day,
    String currency,
    long orders,
    long waitingOrders,
    BigDecimal estimatedFee,
    BigDecimal actualFee,
    BigDecimal difference) {}

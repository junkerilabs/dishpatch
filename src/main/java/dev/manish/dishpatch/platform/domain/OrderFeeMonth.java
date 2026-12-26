package dev.manish.dishpatch.platform.domain;

import java.math.BigDecimal;
import java.time.YearMonth;

/**
 * One location's orders of one month, by whether they carried a Dishpatch fee and why not
 * (KAN-236). Every counted order is in exactly one group.
 *
 * @param location the location
 * @param month the month in the location's time zone
 * @param currency the amounts' currency code
 * @param cash orders paid in person
 * @param zeroTotal online orders with nothing left to pay
 * @param waived card orders whose fee a monthly plan turned off
 * @param cardWithFee card orders with a Dishpatch fee
 * @param cardWithoutFee card orders with none for another reason: a tier of zero, or an order from
 *     before fees were recorded
 * @param dishpatchFees the Dishpatch fees of {@code cardWithFee}, before anything was returned
 */
public record OrderFeeMonth(
    ReportedLocation location,
    YearMonth month,
    String currency,
    Volume cash,
    Volume zeroTotal,
    Volume waived,
    Volume cardWithFee,
    Volume cardWithoutFee,
    BigDecimal dishpatchFees) {

  /**
   * Some orders and what they came to.
   *
   * @param orders how many
   * @param total their totals, before refunds
   */
  public record Volume(long orders, BigDecimal total) {}
}

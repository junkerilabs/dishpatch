package dev.manish.dishpatch.payment.domain;

import jakarta.persistence.Embeddable;
import java.math.BigDecimal;

/**
 * What happened during a drawer session, added up.
 *
 * @param cashSales what orders paid in cash came to
 * @param cashSaleCount how many were paid
 * @param cashRefunds the cash given back
 * @param cashRefundCount how many times
 * @param paidIn the cash put in without a sale
 * @param paidOut the cash taken out without one
 * @param noSaleCount how often the drawer was opened for neither
 * @param discounts what was taken off the orders taken at the till
 * @param discountedOrders how many had something taken off
 * @param cancelledAmount what the till's cancelled orders came to
 * @param cancelledOrders how many
 */
@Embeddable
public record DrawerFigures(
    BigDecimal cashSales,
    Integer cashSaleCount,
    BigDecimal cashRefunds,
    Integer cashRefundCount,
    BigDecimal paidIn,
    BigDecimal paidOut,
    Integer noSaleCount,
    BigDecimal discounts,
    Integer discountedOrders,
    BigDecimal cancelledAmount,
    Integer cancelledOrders) {

  /**
   * What the session adds to the cash it started with.
   *
   * @return sales less refunds, plus the cash paid in, less the cash paid out
   */
  public BigDecimal change() {
    return cashSales.subtract(cashRefunds).add(paidIn).subtract(paidOut);
  }
}

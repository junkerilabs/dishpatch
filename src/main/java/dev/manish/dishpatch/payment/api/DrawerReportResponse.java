package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.order.OrderTender;
import dev.manish.dishpatch.payment.DrawerReport;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * What a till's drawer session came to, or comes to so far while it is open.
 *
 * @param id the session
 * @param locationId the till's location
 * @param deviceId the paired till
 * @param currency the ISO 4217 code of the amounts
 * @param openedBy the staff member who opened it
 * @param openedAt when
 * @param closedAt when it was closed; absent, like the next two, while it is open
 * @param closedBy who counted the cash
 * @param approvedBy the manager or owner who approved closing it; absent when one counted the cash
 * @param openingFloat the cash put in at the start
 * @param tenders what orders were paid with; only cash until a till takes cards
 * @param paidIn the cash put in without a sale
 * @param paidOut the cash taken out without one
 * @param noSaleCount how often the drawer was opened for neither
 * @param expected the cash that should be in the drawer: the opening float, plus cash sales, less
 *     cash refunds, plus what was paid in, less what was paid out
 * @param counted the cash counted; absent while it is open
 * @param difference what was counted less what was expected, negative when cash is missing; absent
 *     while it is open
 * @param discounts what was taken off the orders taken at the till
 * @param discountedOrders how many had something taken off
 * @param cancelledAmount what the till's orders cancelled during the session came to
 * @param cancelledOrders how many
 * @param movements the cash moved without a sale, oldest first
 */
public record DrawerReportResponse(
    UUID id,
    UUID locationId,
    UUID deviceId,
    String currency,
    UUID openedBy,
    Instant openedAt,
    Instant closedAt,
    UUID closedBy,
    UUID approvedBy,
    BigDecimal openingFloat,
    List<TenderTotal> tenders,
    BigDecimal paidIn,
    BigDecimal paidOut,
    int noSaleCount,
    BigDecimal expected,
    BigDecimal counted,
    BigDecimal difference,
    BigDecimal discounts,
    int discountedOrders,
    BigDecimal cancelledAmount,
    int cancelledOrders,
    List<DrawerMovementResponse> movements) {

  static DrawerReportResponse of(DrawerReport report) {
    Optional<DrawerReport.Closing> closing = report.closing();
    return new DrawerReportResponse(
        report.id(),
        report.locationId(),
        report.deviceId(),
        report.openingFloat().currency().getCurrencyCode(),
        report.openedBy(),
        report.openedAt(),
        closing.map(DrawerReport.Closing::at).orElse(null),
        closing.map(DrawerReport.Closing::by).orElse(null),
        closing.flatMap(DrawerReport.Closing::approvedBy).orElse(null),
        report.openingFloat().amount(),
        List.of(
            new TenderTotal(
                OrderTender.Type.CASH,
                report.cashSales().amount(),
                report.cashSaleCount(),
                report.cashRefunds().amount(),
                report.cashRefundCount())),
        report.paidIn().amount(),
        report.paidOut().amount(),
        report.noSaleCount(),
        report.expected().amount(),
        closing.map(closed -> closed.counted().amount()).orElse(null),
        closing.map(closed -> closed.difference().amount()).orElse(null),
        report.discounts().amount(),
        report.discountedOrders(),
        report.cancelledAmount().amount(),
        report.cancelledOrders(),
        report.movements().stream().map(DrawerMovementResponse::of).toList());
  }

  /**
   * What orders paid one way came to.
   *
   * @param type how they were paid
   * @param sales what was taken
   * @param saleCount how many orders were paid
   * @param refunds what was given back
   * @param refundCount how many times
   */
  public record TenderTotal(
      OrderTender.Type type,
      BigDecimal sales,
      int saleCount,
      BigDecimal refunds,
      int refundCount) {}
}

package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.order.OrderTender;
import dev.manish.dishpatch.payment.DrawerReport;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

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
 * @param tenders what orders were paid with at this till meanwhile, cash first
 * @param paidIn the cash put in without a sale
 * @param paidOut the cash taken out without one
 * @param noSaleCount how often the drawer was opened for neither
 * @param expected the cash that should be in the drawer: the opening float, plus cash sales, less
 *     cash refunds, plus what was paid in, less what was paid out, plus the cash for gift cards
 * @param counted the cash counted; absent while it is open
 * @param difference what was counted less what was expected, negative when cash is missing; absent
 *     while it is open
 * @param discounts what was taken off the orders taken at the till
 * @param discountedOrders how many had something taken off
 * @param cancelledAmount what the till's orders cancelled during the session came to
 * @param cancelledOrders how many
 * @param movements the cash moved without a sale, oldest first
 * @param giftCards what guests paid for gift cards at the till and got back for them, in cash and
 *     by card; the cash is in expected, and none of it is in tenders, because a sold card is no
 *     order; empty for nothing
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
    List<DrawerMovementResponse> movements,
    List<GiftCardTotal> giftCards) {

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
        tenders(report),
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
        report.movements().stream().map(DrawerMovementResponse::of).toList(),
        Stream.of(
                GiftCardTotal.of(OrderTender.Type.CASH, report.giftCards().cash()),
                GiftCardTotal.of(OrderTender.Type.CARD, report.giftCards().card()))
            .filter(total -> total.sales() > 0 || total.payouts() > 0)
            .toList());
  }

  private static List<TenderTotal> tenders(DrawerReport report) {
    TenderTotal cash =
        new TenderTotal(
            OrderTender.Type.CASH,
            report.cashSales().amount(),
            report.cashSaleCount(),
            BigDecimal.ZERO.setScale(report.cashSales().amount().scale()),
            report.cashRefunds().amount(),
            report.cashRefundCount());
    return Stream.concat(
            Stream.of(cash),
            report.otherWays().stream()
                .map(way ->
                    new TenderTotal(
                        way.type(),
                        way.sales().amount(),
                        way.saleCount(),
                        way.tips().amount(),
                        way.refunds().amount(),
                        way.refundCount())))
        .toList();
  }

  /**
   * What guests paid for gift cards in one way.
   *
   * @param type in cash or on the card machine
   * @param sold for new cards and more on old ones
   * @param sales how many times
   * @param paidOut what guests got back for cards
   * @param payouts how many times
   */
  public record GiftCardTotal(
      OrderTender.Type type, BigDecimal sold, int sales, BigDecimal paidOut, int payouts) {

    private static GiftCardTotal of(OrderTender.Type type, DrawerReport.GiftCardWay way) {
      return new GiftCardTotal(
          type, way.sold().amount(), way.sales(), way.paidOut().amount(), way.payouts());
    }
  }

  /**
   * What orders paid one way came to.
   *
   * @param type how they were paid
   * @param sales what was taken, tips included
   * @param saleCount how many payments
   * @param tips the tips that guests left on the card machine
   * @param refunds what was given back
   * @param refundCount how many times
   */
  public record TenderTotal(
      OrderTender.Type type,
      BigDecimal sales,
      int saleCount,
      BigDecimal tips,
      BigDecimal refunds,
      int refundCount) {}
}

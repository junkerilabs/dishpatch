package dev.manish.dishpatch.payment;

import dev.manish.dishpatch.order.OrderTender;
import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * What a till's drawer session came to (KAN-377), or comes to so far while it is open.
 *
 * @param id the session
 * @param locationId the till's location
 * @param deviceId the till
 * @param openedBy who opened it
 * @param openedAt when
 * @param closing how it was closed, or empty while it is open
 * @param openingFloat the cash put in at the start
 * @param cashSales what orders paid in cash came to
 * @param cashSaleCount how many were paid
 * @param cashRefunds the cash given back
 * @param cashRefundCount how many times
 * @param otherWays what the till took and gave back in other ways meanwhile, in the order of the
 *     ways to pay; none of it is in the drawer
 * @param paidIn the cash put in without a sale
 * @param paidOut the cash taken out without one
 * @param noSaleCount how often the drawer was opened for neither
 * @param expected the cash that should be in the drawer
 * @param discounts what was taken off the orders taken at the till
 * @param discountedOrders how many had something taken off
 * @param cancelledAmount what the till's cancelled orders came to
 * @param cancelledOrders how many
 * @param movements the cash put in and taken out, oldest first
 * @param earlierCounts the counts before the drawer was opened again, oldest first (KAN-498)
 * @param names what those who counted it or opened it again are called, by user id
 * @param giftCards what guests paid for gift cards at the till meanwhile; the cash is in the drawer
 */
public record DrawerReport(
    UUID id,
    UUID locationId,
    UUID deviceId,
    UUID openedBy,
    Instant openedAt,
    Optional<Closing> closing,
    Money openingFloat,
    Money cashSales,
    int cashSaleCount,
    Money cashRefunds,
    int cashRefundCount,
    List<OtherWay> otherWays,
    Money paidIn,
    Money paidOut,
    int noSaleCount,
    Money expected,
    Money discounts,
    int discountedOrders,
    Money cancelledAmount,
    int cancelledOrders,
    List<Movement> movements,
    List<EarlierCount> earlierCounts,
    Map<UUID, String> names,
    GiftCards giftCards) {

  /** Copies the lists and the names. */
  public DrawerReport {
    otherWays = List.copyOf(otherWays);
    movements = List.copyOf(movements);
    earlierCounts = List.copyOf(earlierCounts);
    names = Map.copyOf(names);
  }

  /**
   * What somebody in this report is called.
   *
   * @param person a staff member's user id
   * @return the name, or empty for somebody whose account is gone
   */
  public Optional<String> nameOf(UUID person) {
    return Optional.ofNullable(names.get(person));
  }

  /**
   * What guests paid for gift cards and got back for them (KAN-500).
   *
   * @param cash in cash
   * @param card on the restaurant's own card machine
   */
  public record GiftCards(GiftCardWay cash, GiftCardWay card) {

    /**
     * What gift cards changed the cash in the drawer by.
     *
     * @return the amount; negative when more went out than came in
     */
    public Money cashChange() {
      return new Money(
          cash.sold().amount().subtract(cash.paidOut().amount()), cash.sold().currency());
    }
  }

  /**
   * What guests paid for gift cards in one way.
   *
   * @param sold for new cards and more on old ones
   * @param sales how many times
   * @param paidOut what guests got back for cards
   * @param payouts how many times
   */
  public record GiftCardWay(Money sold, int sales, Money paidOut, int payouts) {}

  /**
   * What one way to pay, other than cash, came to.
   *
   * @param type how orders were paid
   * @param sales what was taken, tips included
   * @param saleCount how many payments
   * @param tips the tips in the sales
   * @param refunds what was given back
   * @param refundCount how many times
   */
  public record OtherWay(
      OrderTender.Type type,
      Money sales,
      int saleCount,
      Money tips,
      Money refunds,
      int refundCount) {}

  /**
   * How a session was closed.
   *
   * @param at when
   * @param by who counted the cash
   * @param approvedBy the manager or owner who approved it, or empty when one counted it
   * @param counted the cash in the drawer
   * @param difference what was counted less what was expected: negative when cash is missing
   */
  public record Closing(
      Instant at, UUID by, Optional<UUID> approvedBy, Money counted, Money difference) {}

  /**
   * A count that no longer stands, because the drawer was opened again after it.
   *
   * @param closing how the session was closed then
   * @param reopenedAt when it was opened again
   * @param reopenedBy who opened it again
   * @param approvedBy the manager or owner who approved that, or empty when one did it
   * @param reason why
   */
  public record EarlierCount(
      Closing closing,
      Instant reopenedAt,
      UUID reopenedBy,
      Optional<UUID> approvedBy,
      String reason) {}

  /**
   * Cash moved without a sale.
   *
   * @param id the movement
   * @param kind in, out or neither
   * @param amount how much; zero for neither
   * @param reason why
   * @param madeBy who did it
   * @param approvedBy the manager or owner who approved it, or empty when none was asked
   * @param at when
   */
  public record Movement(
      UUID id,
      DrawerMovementKind kind,
      Money amount,
      String reason,
      UUID madeBy,
      Optional<UUID> approvedBy,
      Instant at) {}
}

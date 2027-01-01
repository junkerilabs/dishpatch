package dev.manish.dishpatch.cart;

import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Checks a cart before an order is placed (KAN-95). Runs in the current tenant. */
public interface CartChecks {

  /**
   * Checks that the location takes the order now, that every item and choice is on its menu and
   * available, that each group's choice limits are met, that the location offers the fulfillment
   * and delivers to the place, and that the subtotal reaches the minimum order.
   *
   * @param cart the cart
   * @return the checked cart, with names and prices
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location, or one of the {@link CartErrorCode}s for the first rule the cart
   *     breaks
   */
  CheckedCart check(Cart cart);

  /**
   * Checks an everyday order that staff take at the location (KAN-367). The menu and its rules are
   * the same, but staff also sell items hidden from the website, and nothing that only limits
   * online ordering stops them: opening hours, a pause, the smallest order for pickup, whether
   * pickup is offered, and the times offered for later. A delivery has the location's area, fee and
   * smallest order as on the website, unless staff deliver {@linkplain Cart.Delivery#anyway()
   * anyway} (KAN-488).
   *
   * @param cart the cart
   * @return the checked cart, with names and prices
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location, or one of the {@link CartErrorCode}s for the first rule the cart
   *     breaks
   */
  CheckedCart checkByStaff(Cart cart);

  /**
   * Checks an order that staff already sold at the location while their till had no connection
   * (KAN-382), as {@link #checkByStaff} does. The guest has it, so nothing that ran out since stops
   * it, and neither does a pickup time that has passed.
   *
   * @param cart the cart, for pickup or to eat in
   * @return the checked cart, with names and today's prices
   * @throws dev.manish.dishpatch.shared.error.DomainException as {@link #checkByStaff} does
   */
  CheckedCart checkSoldByStaff(Cart cart);

  /**
   * Checks lines that staff add to an order they took, as {@link #checkByStaff} does.
   *
   * @param locationId the location
   * @param lines the lines, which may be none
   * @return the checked lines, with names and prices
   * @throws dev.manish.dishpatch.shared.error.DomainException as {@link #checkByStaff} does
   */
  List<CheckedCart.Line> checkLinesByStaff(UUID locationId, List<Cart.Line> lines);

  /**
   * Checks where staff deliver an order they already took, as {@link #checkByStaff} does.
   *
   * @param locationId the location
   * @param place the address
   * @param subtotal what the order's dishes come to
   * @return the delivery fee
   * @throws dev.manish.dishpatch.shared.error.DomainException as {@link #checkByStaff} does
   */
  Money checkDeliveryByStaff(UUID locationId, Cart.Delivery place, Money subtotal);

  /**
   * Checks a later time that staff name for an order they take: any time in the next year.
   *
   * @param locationId the location
   * @param fulfillment pickup, delivery or to eat in
   * @param requested the time asked for
   * @return when the kitchen has to start
   * @throws dev.manish.dishpatch.shared.error.DomainException with the {@link CartErrorCode} of the
   *     rule the time breaks
   */
  Instant checkTimeByStaff(UUID locationId, Fulfillment fulfillment, Instant requested);

  /**
   * Checks that the location offers a later time (KAN-298), such as when staff move an order to it.
   *
   * @param locationId the location
   * @param fulfillment pickup or delivery
   * @param requested the time asked for
   * @return when the kitchen has to start to have the order ready by then
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location, or the {@link CartErrorCode} of the rule the time breaks
   */
  Instant checkTime(UUID locationId, Fulfillment fulfillment, Instant requested);

  /**
   * Checks that the location hands catering over at a time (KAN-304), such as when staff move a
   * catering order to it.
   *
   * @param locationId the location
   * @param requested the time asked for
   * @return when the kitchen has to start, and the date the order counts under
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location, or the {@link CartErrorCode} of the rule the time breaks
   */
  CateringTime checkCateringTime(UUID locationId, Instant requested);

  /**
   * A time a location hands catering over at.
   *
   * @param kitchenAt when the kitchen has to start
   * @param date the date at the location, which its daily limit counts by
   */
  record CateringTime(Instant kitchenAt, LocalDate date) {}
}

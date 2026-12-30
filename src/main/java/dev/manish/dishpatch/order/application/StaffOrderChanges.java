package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.cart.CartChecks;
import dev.manish.dishpatch.cart.CheckedCart;
import dev.manish.dishpatch.order.OrderChangedByStaff;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.domain.GivenDiscount;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.OrderLine;
import dev.manish.dishpatch.order.domain.StaffChange;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.OrderPricing;
import dev.manish.dishpatch.pricing.StaffDiscount;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Staff change an order they took until the guest pays for it: someone who called ahead adds a dish
 * while the kitchen is already cooking. It is priced again as placing it does, the kitchen sees
 * what is new, and the audit log keeps what was there.
 */
@Service
public class StaffOrderChanges {

  private final OrderRepository orders;
  private final CartChecks carts;
  private final NewLines newLines;
  private final OrderPricing pricing;
  private final KitchenTickets kitchen;
  private final CustomItemAudit customItems;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param orders reads and saves orders
   * @param carts checks new lines and another time
   * @param newLines snapshots new lines
   * @param pricing prices the order again
   * @param kitchen puts what is new back on the kitchen's screens
   * @param customItems records what staff named and priced themselves
   * @param events publishes the change and its audit event
   * @param clock when it changes
   */
  StaffOrderChanges(
      OrderRepository orders,
      CartChecks carts,
      NewLines newLines,
      OrderPricing pricing,
      KitchenTickets kitchen,
      CustomItemAudit customItems,
      ApplicationEventPublisher events,
      Clock clock) {
    this.orders = orders;
    this.carts = carts;
    this.newLines = newLines;
    this.pricing = pricing;
    this.kitchen = kitchen;
    this.customItems = customItems;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Makes an order what staff ask for.
   *
   * @param orderId the order
   * @param ask the whole order as it is to be
   * @param precondition the version the staff member read
   * @param staff who changes it
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#ORDER_NOT_CHANGEABLE}, {@code VALIDATION_FAILED} for a line that is not on
   *     the order, a precondition code or the cart's codes for what cannot be ordered
   */
  @Transactional
  public void change(UUID orderId, Ask ask, IfMatch precondition, StaffMember staff) {
    Order order =
        orders
            .findById(orderId)
            .filter(found -> staff.worksAt(found.getLocationId()))
            .orElseThrow(OrderQueries::notFound);
    precondition.check(order.getVersion());
    if (!order.isChangeableByStaff()) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_CHANGEABLE,
          "Only an order that staff took and nobody paid for yet can be changed.");
    }
    UUID locationId = order.getLocationId();
    final Map<UUID, Integer> before =
        order.getLines().stream()
            .collect(Collectors.toMap(OrderLine::getId, OrderLine::getQuantity));
    if (!before.keySet().containsAll(ask.kept().keySet())) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED, "A lineId names no line of this order.");
    }
    final Money totalBefore = order.getTotal();
    final Optional<String> noteBefore = order.getSpecialInstructions();
    final Optional<Instant> timeBefore = order.getRequestedTime();
    List<CheckedCart.Line> added = carts.checkLinesByStaff(locationId, ask.added());
    // The database keeps microseconds, and the lines of one change are told by its time.
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    order.changeByStaff(
        new StaffChange(
            ask.fulfillment(),
            ask.label(),
            ask.specialInstructions(),
            ask.guest(),
            schedule(order, ask),
            ask.kept(),
            newLines.toAdd(locationId, added)),
        now);
    reprice(order);
    orders.saveAndFlush(order);
    List<OrderLine> fresh =
        order.getLines().stream().filter(line -> line.isChangedAt(now)).toList();
    kitchen.changedByStaff(order, fresh);
    customItems.sold(orderId, staff.userId(), ask.added());
    events.publishEvent(
        new OrderChangedByStaff(
            orderId,
            locationId,
            staff.userId(),
            !fresh.isEmpty()
                || !order.getLinesRemovedLast().isEmpty()
                || !noteBefore.equals(order.getSpecialInstructions()),
            !timeBefore.equals(order.getRequestedTime())));
    events.publishEvent(
        new AuditEvent(
                "ORDER_CHANGED_AT_TILL",
                AuditEvent.Outcome.SUCCESS,
                staff.userId(),
                "order",
                orderId.toString())
            .withDetail(describe(order, fresh, before, totalBefore)));
  }

  /** The same time stays as it was, though it may have passed; another one is checked. */
  private Optional<NewOrder.Schedule> schedule(Order order, Ask ask) {
    if (ask.requestedTime().isEmpty()) {
      return Optional.empty();
    }
    Instant asked = ask.requestedTime().get();
    Optional<Instant> kitchenAt = order.getKitchenAt();
    if (kitchenAt.isPresent()
        && order
            .getRequestedTime()
            .filter(time ->
                time.truncatedTo(ChronoUnit.MILLIS).equals(asked.truncatedTo(ChronoUnit.MILLIS)))
            .isPresent()) {
      return Optional.of(
          new NewOrder.Schedule(order.getRequestedTime().get(), kitchenAt.get(), Optional.empty()));
    }
    return Optional.of(
        new NewOrder.Schedule(
            asked,
            carts.checkTimeByStaff(order.getLocationId(), ask.fulfillment(), asked),
            Optional.empty()));
  }

  /** The staff discount stays: a percent is worked out again, an amount takes no more than all. */
  private void reprice(Order order) {
    Optional<GivenDiscount> given = order.getStaffDiscount();
    Money left = order.getDiscountable();
    Money off =
        given
            .map(discount -> pricing.staffDiscount(asGiven(discount), left))
            .orElse(Money.zero(left.currency()));
    var priced = pricing.price(order.repricedWith(off));
    if (given.isEmpty()) {
      order.removeStaffDiscount(priced);
      return;
    }
    GivenDiscount discount = given.get();
    order.discountByStaff(
        new GivenDiscount(off.amount(), discount.percent(), discount.reason(), discount.note()),
        priced);
  }

  private static StaffDiscount asGiven(GivenDiscount discount) {
    return discount.percent() == null
        ? new StaffDiscount(StaffDiscount.Unit.AMOUNT, discount.amount())
        : new StaffDiscount(StaffDiscount.Unit.PERCENT, discount.percent());
  }

  /** What changed, for the audit log, with the total before and after. */
  private static String describe(
      Order order, List<OrderLine> fresh, Map<UUID, Integer> before, Money totalBefore) {
    List<String> parts = new ArrayList<>();
    parts.add(
        "%s to %s %s"
            .formatted(
                totalBefore.amount().toPlainString(),
                order.getTotal().amount().toPlainString(),
                totalBefore.currency().getCurrencyCode()));
    order
        .getLinesRemovedLast()
        .forEach(line ->
            parts.add("took off %d x %s".formatted(line.getQuantity(), line.getItemName())));
    for (OrderLine line : fresh) {
      Integer was = before.get(line.getId());
      if (was == null) {
        parts.add("added %d x %s".formatted(line.getQuantity(), line.getItemName()));
      } else if (was == line.getQuantity()) {
        parts.add("another note on %s".formatted(line.getItemName()));
      } else {
        parts.add("%d x %s, was %d".formatted(line.getQuantity(), line.getItemName(), was));
      }
    }
    return String.join("; ", parts);
  }

  /**
   * An order as staff ask for it.
   *
   * @param fulfillment to go or to eat in
   * @param label what staff call it; empty for none
   * @param specialInstructions the note for the whole order; empty for none
   * @param guest who it is for, or empty to leave that as it is
   * @param requestedTime the later time it is for, or empty for as soon as possible
   * @param kept the lines that stay, by their id
   * @param added the new lines
   */
  public record Ask(
      Fulfillment fulfillment,
      Optional<String> label,
      String specialInstructions,
      Optional<OrderCustomer.WalkIn> guest,
      Optional<Instant> requestedTime,
      Map<UUID, StaffChange.KeptLine> kept,
      List<Cart.Line> added) {

    /** Copies the lines. */
    public Ask {
      Objects.requireNonNull(fulfillment, "fulfillment");
      kept = Map.copyOf(kept);
      added = List.copyOf(added);
    }
  }
}

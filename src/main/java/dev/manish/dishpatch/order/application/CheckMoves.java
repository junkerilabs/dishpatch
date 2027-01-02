package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.order.OrderChangedByStaff;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.domain.GivenLineDiscount;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderLine;
import dev.manish.dishpatch.order.domain.OrderNumberFormat;
import dev.manish.dishpatch.order.domain.OrderStatusChange;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.OrderStatusChangeRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Staff move dishes from one unpaid check to another, give a guest a check of their own, or put two
 * checks together (KAN-489). A dish keeps its price, its course and what the kitchen did with it,
 * so nothing is cooked twice.
 */
@Service
public class CheckMoves {

  private final OrderRepository orders;
  private final OrderStatusChangeRepository history;
  private final StaffDiscounts discounts;
  private final KitchenTickets kitchen;
  private final OrderNumbers numbers;
  private final ServiceCharges charges;
  private final LocationOrdering locations;
  private final LocationProfiles profiles;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param orders reads and saves both checks
   * @param history notes that a check ended
   * @param discounts prices both again
   * @param kitchen takes the dishes' marks along
   * @param numbers gives a new check its number
   * @param charges keeps the service charge to the number of guests
   * @param locations knows how the location's numbers begin
   * @param profiles knows its time zone
   * @param events publishes the change and its audit events
   * @param clock when a check is opened or ended
   */
  @SuppressWarnings("java:S107") // Each collaborator is a separate concern.
  CheckMoves(
      OrderRepository orders,
      OrderStatusChangeRepository history,
      StaffDiscounts discounts,
      KitchenTickets kitchen,
      OrderNumbers numbers,
      ServiceCharges charges,
      LocationOrdering locations,
      LocationProfiles profiles,
      ApplicationEventPublisher events,
      Clock clock) {
    this.orders = orders;
    this.history = history;
    this.discounts = discounts;
    this.kitchen = kitchen;
    this.numbers = numbers;
    this.charges = charges;
    this.locations = locations;
    this.profiles = profiles;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Moves dishes to another check. A check that has none left is over, and its guests count with
   * the other one's.
   *
   * @param orderId the check that gives dishes
   * @param ask which, and where to
   * @param precondition the version of it that the staff member read
   * @param staff who moves them
   * @return the check that has the dishes now
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#ORDER_NOT_CHANGEABLE} when one of the two is paid or closed, {@link
   *     OrderErrorCode#ORDER_NOT_JOINABLE}, {@code VALIDATION_FAILED} for a line or a number of
   *     units that the check does not have, or a precondition code
   */
  @Transactional
  public UUID move(UUID orderId, Ask ask, IfMatch precondition, StaffMember staff) {
    // Always in the same order, so two tills that join the same checks never wait for each other.
    Stream.concat(Stream.of(orderId), ask.target().stream())
        .sorted()
        .forEach(orders::findLockedById);
    Order order = find(orderId, staff);
    precondition.check(order.getVersion());
    order.requireChangeableByStaff(false);
    Map<UUID, Integer> units = units(order, ask.units());
    boolean all =
        order.getLines().stream()
            .allMatch(line -> units.getOrDefault(line.getId(), 0) == line.getQuantity());
    Order target =
        ask.target()
            .map(id -> find(id, staff))
            .orElseGet(() -> orders.saveAndFlush(newCheck(order, all, staff)));
    target.requireChangeableByStaff(false);
    // What came off a dish goes along with it, and what comes off by itself is worked out again.
    if (all
        && order
            .getBreakdown()
            .discount()
            .isGreaterThan(order.getLineDiscounts().plus(order.getAutomaticDiscount()))) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_JOINABLE,
          "Take the discount off this check first. It would be lost with it.");
    }
    final Money foodBefore = order.getLinesTotal();
    final Money targetBefore = target.getLinesTotal();
    final Set<UUID> done = kitchen.doneBeforeMove(order, target);
    Map<UUID, OrderLine> given = order.giveTo(target, units);
    seat(given, ask, all, target);
    Money moved =
        new Money(
            given.values().stream()
                .flatMap(line -> line.getStaffDiscount().stream())
                .map(GivenLineDiscount::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add),
            foodBefore.currency());
    discounts.reprice(target, targetBefore, target.getGivenByStaff().plus(moved), staff);
    if (all) {
      final Optional<Integer> guestsBefore = target.getSeating().guests();
      end(order, target, staff);
      if (charges.follow(target, guestsBefore)) {
        charges.reprice(target);
      }
    } else {
      discounts.reprice(order, foodBefore, order.getGivenByStaff().minus(moved), staff);
    }
    orders.saveAndFlush(target);
    orders.saveAndFlush(order);
    kitchen.moved(order, target, given, done);
    String what = describe(given);
    told(order, staff, all ? "ORDER_JOINED" : "ORDER_LINES_MOVED", what, "to", target);
    told(target, staff, "ORDER_LINES_RECEIVED", what, "from", order);
    return target.getId();
  }

  /** How many of each line go: everything when staff name none. */
  private static Map<UUID, Integer> units(Order order, Map<UUID, Integer> asked) {
    Map<UUID, Integer> there =
        order.getLines().stream()
            .collect(Collectors.toMap(OrderLine::getId, OrderLine::getQuantity));
    if (asked.isEmpty()) {
      return there;
    }
    asked.forEach((line, count) -> {
      if (count > there.getOrDefault(line, 0)) {
        throw new DomainException(
            PlatformErrorCode.VALIDATION_FAILED, "This check has no such line, or fewer of it.");
      }
    });
    return new HashMap<>(asked);
  }

  private Order newCheck(Order order, boolean all, StaffMember staff) {
    if (all) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED, "Leave a dish on this check, or name another one.");
    }
    UUID locationId = order.getLocationId();
    String number =
        numbers.next(
            locationId,
            profiles.find(locationId).orElseThrow(OrderQueries::notFound).timeZone(),
            new OrderNumberFormat(locations.charges(locationId).orderPrefix(), false),
            clock.instant());
    return order.newCheck(number, OrderSource.till(staff.userId(), order.getSource().device()));
  }

  /**
   * A guest's place goes along to a new check. Of two checks that are put together the second's
   * guests sit after the first's, and a dish that another check takes over is for the whole table.
   */
  private static void seat(Map<UUID, OrderLine> given, Ask ask, boolean all, Order target) {
    if (ask.target().isEmpty()) {
      return;
    }
    int after = all ? target.getSeating().guests().orElse(0) : 0;
    given
        .values()
        .forEach(line ->
            line.seatAt(
                line.getService()
                    .seat()
                    .filter(seat -> all && after > 0 && seat + after <= LINE_SEATS_MAX)
                    .map(seat -> seat + after)
                    .orElse(null)));
  }

  private static final int LINE_SEATS_MAX = 99;

  private void end(Order order, Order target, StaffMember staff) {
    OrderStatus from = order.joinedInto(target);
    history.save(
        OrderStatusChange.byUser(
            order.getId(),
            from,
            OrderStatus.CANCELLED,
            staff.userId(),
            "Put together with order %s.".formatted(target.getOrderNumber()),
            clock.instant()));
  }

  private Order find(UUID orderId, StaffMember staff) {
    return orders
        .findLockedById(orderId)
        .filter(found -> staff.worksAt(found.getLocationId()))
        .orElseThrow(OrderQueries::notFound);
  }

  private static String describe(Map<UUID, OrderLine> given) {
    return given.values().stream()
        .map(line -> "%d x %s".formatted(line.getQuantity(), line.getItemName()))
        .collect(Collectors.joining("; "));
  }

  private void told(
      Order order, StaffMember staff, String action, String what, String way, Order other) {
    events.publishEvent(
        new OrderChangedByStaff(
            order.getId(), order.getLocationId(), staff.userId(), false, false));
    events.publishEvent(
        new AuditEvent(
                action,
                AuditEvent.Outcome.SUCCESS,
                staff.userId(),
                "order",
                order.getId().toString())
            .withDetail("%s %s order %s".formatted(what, way, other.getOrderNumber())));
  }

  /**
   * What goes where.
   *
   * @param target the check that gets the dishes, or empty for a new one beside the first
   * @param units how many of each line, by its id; none for everything
   */
  public record Ask(Optional<UUID> target, Map<UUID, Integer> units) {

    /** Copies the units. */
    public Ask {
      units = Map.copyOf(units);
    }
  }
}

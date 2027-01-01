package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.CourseSent;
import dev.manish.dishpatch.order.OrderChangedByStaff;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.Seating;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderLine;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What a server does for a table while its guests eat (KAN-485, KAN-486). */
@Service
public class TableOrders {

  private final OrderRepository orders;
  private final TableService tables;
  private final ServiceCharges charges;
  private final KitchenTickets kitchen;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param orders reads and saves orders
   * @param tables knows the location's tables
   * @param charges keeps the service charge to the number of guests
   * @param kitchen puts a course on the kitchen's screens
   * @param events publishes each change and its audit event
   * @param clock when a course is sent
   */
  TableOrders(
      OrderRepository orders,
      TableService tables,
      ServiceCharges charges,
      KitchenTickets kitchen,
      ApplicationEventPublisher events,
      Clock clock) {
    this.orders = orders;
    this.tables = tables;
    this.charges = charges;
    this.kitchen = kitchen;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Seats an order's guests at another table, or counts them again. No dish changes, so this also
   * works once it is paid. Until then the number of guests can bring a service charge, or end it.
   *
   * @param orderId the order
   * @param tableId the table, or empty for none
   * @param guests how many they are, or empty for unknown
   * @param precondition the version the staff member read
   * @param staff who moves them
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#ORDER_NOT_SEATABLE}, {@code VALIDATION_FAILED} for a table that the location
   *     does not have, or a precondition code
   */
  @Transactional
  public void seat(
      UUID orderId,
      Optional<UUID> tableId,
      Optional<Integer> guests,
      IfMatch precondition,
      StaffMember staff) {
    Order order = find(orderId, staff);
    precondition.check(order.getVersion());
    final Seating before = order.getSeating();
    UUID locationId = order.getLocationId();
    Seating now = new Seating(tableId.map(id -> tables.table(locationId, id)), guests);
    if (now.equals(before)) {
      return;
    }
    order.moveGuests(now);
    if (charges.follow(order, before.guests())) {
      charges.reprice(order);
    }
    orders.saveAndFlush(order);
    events.publishEvent(new OrderChangedByStaff(orderId, locationId, staff.userId(), false, false));
    events.publishEvent(new KitchenTicketChanged(orderId, locationId));
    audit(
        "ORDER_TABLE_CHANGED", "%s to %s".formatted(describe(before), describe(now)), order, staff);
  }

  /**
   * Gives every held dish of a course to the kitchen. It cannot be taken back.
   *
   * @param orderId the order
   * @param courseId the course
   * @param staff who sends it
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} or {@link
   *     OrderErrorCode#ORDER_COURSE_NOT_HELD}, also when another till sent it first
   */
  @Transactional
  public void send(UUID orderId, UUID courseId, StaffMember staff) {
    Order order = find(orderId, staff);
    // The database keeps microseconds, and the lines of one change are told by its time.
    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    List<OrderLine> course = order.sendCourse(courseId, now);
    orders.saveAndFlush(order);
    kitchen.changedByStaff(order, course);
    events.publishEvent(new CourseSent(orderId, order.getLocationId(), staff.userId(), courseId));
    audit(
        "ORDER_COURSE_SENT",
        "%s, %d dishes"
            .formatted(
                course.getFirst().getService().course().orElseThrow().name(),
                course.stream().mapToInt(OrderLine::getQuantity).sum()),
        order,
        staff);
  }

  private Order find(UUID orderId, StaffMember staff) {
    return orders
        .findById(orderId)
        .filter(found -> staff.worksAt(found.getLocationId()))
        .orElseThrow(OrderQueries::notFound);
  }

  private void audit(String action, String detail, Order order, StaffMember staff) {
    events.publishEvent(
        new AuditEvent(
                action,
                AuditEvent.Outcome.SUCCESS,
                staff.userId(),
                "order",
                order.getId().toString())
            .withDetail(detail));
  }

  private static String describe(Seating seating) {
    return "%s, %s guests"
        .formatted(
            seating.tableLabel().orElse("no table"),
            seating.guests().map(String::valueOf).orElse("uncounted"));
  }
}

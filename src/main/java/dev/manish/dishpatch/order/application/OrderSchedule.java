package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.cart.CartChecks;
import dev.manish.dishpatch.order.OrderTimeChanged;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Moves orders for a later time to another time the location offers (KAN-301). */
@Service
public class OrderSchedule {

  private final OrderRepository orders;
  private final CartChecks times;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param orders reads and saves orders
   * @param times checks that the location offers a time, as at checkout
   * @param events publishes the change and its audit event
   */
  OrderSchedule(OrderRepository orders, CartChecks times, ApplicationEventPublisher events) {
    this.orders = orders;
    this.times = times;
    this.events = events;
  }

  /**
   * Moves an order to another time for a restaurant worker. The same time again changes nothing, so
   * the customer is not emailed twice.
   *
   * @param orderId the order
   * @param requested the new time
   * @param precondition the version the worker read
   * @param staff who is asking and where they work
   * @throws DomainException with {@link dev.manish.dishpatch.order.OrderErrorCode#ORDER_NOT_FOUND},
   *     a precondition code, the code of an order that cannot move, or the cart's code for a time
   *     the location does not offer
   */
  @Transactional
  public void move(UUID orderId, Instant requested, IfMatch precondition, StaffMember staff) {
    Order order =
        orders
            .findById(orderId)
            .filter(found -> staff.worksAt(found.getLocationId()))
            .orElseThrow(OrderQueries::notFound);
    precondition.check(order.getVersion());
    if (order.getRequestedTime().filter(requested::equals).isPresent()) {
      return;
    }
    Instant kitchenAt = times.checkTime(order.getLocationId(), order.getFulfillment(), requested);
    order.reschedule(new NewOrder.Schedule(requested, kitchenAt));
    orders.saveAndFlush(order);
    events.publishEvent(new OrderTimeChanged(orderId, order.getLocationId(), requested));
    events.publishEvent(
        new AuditEvent(
            "ORDER_TIME_CHANGED",
            AuditEvent.Outcome.SUCCESS,
            staff.userId(),
            "order",
            orderId.toString()));
  }
}

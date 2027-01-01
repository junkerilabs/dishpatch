package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.CourseSent;
import dev.manish.dishpatch.order.OrderChangedByStaff;
import dev.manish.dishpatch.order.OrderDeliveryChanged;
import dev.manish.dishpatch.order.OrderDiscounted;
import dev.manish.dishpatch.order.OrderPaid;
import dev.manish.dishpatch.order.OrderPaidAtTill;
import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.order.OrderRefunded;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.order.OrderTimeChanged;
import dev.manish.dishpatch.shared.persistence.LiveUpdates;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tells every API instance about a change to an order (KAN-107). PostgreSQL delivers the message
 * when the publisher's transaction commits and drops it when the transaction rolls back, so no
 * screen hears of a change that did not happen.
 */
@Component
class OrderChangePublisher {

  private final LiveUpdates updates;
  private final JsonMapper json;
  private final Clock clock;

  /**
   * Creates the publisher.
   *
   * @param updates reaches every instance
   * @param json writes the message
   * @param clock the time of a change whose event does not say it
   */
  OrderChangePublisher(LiveUpdates updates, JsonMapper json, Clock clock) {
    this.updates = updates;
    this.json = json;
    this.clock = clock;
  }

  @EventListener
  void onOrderPlaced(OrderPlaced event) {
    send(
        new OrderChange(
            event.orderId(),
            event.locationId(),
            OrderChange.Type.PLACED,
            Optional.of(OrderStatus.PENDING),
            Optional.of(event.channel()),
            Optional.empty(),
            event.placedAt(),
            event.awaitsPayment()));
  }

  @EventListener
  void onOrderStatusChanged(OrderStatusChanged event) {
    send(
        event.orderId(),
        event.locationId(),
        OrderChange.Type.STATUS,
        Optional.of(event.to()),
        event.changedAt());
  }

  @EventListener
  void onOrderPaid(OrderPaid event) {
    send(
        event.orderId(),
        event.locationId(),
        OrderChange.Type.PAYMENT,
        Optional.empty(),
        clock.instant());
  }

  @EventListener
  void onOrderPaidAtTill(OrderPaidAtTill event) {
    send(
        event.orderId(),
        event.locationId(),
        OrderChange.Type.PAYMENT,
        Optional.empty(),
        clock.instant());
  }

  @EventListener
  void onOrderDiscounted(OrderDiscounted event) {
    send(
        event.orderId(),
        event.locationId(),
        OrderChange.Type.PAYMENT,
        Optional.empty(),
        clock.instant());
  }

  @EventListener
  void onOrderChangedByStaff(OrderChangedByStaff event) {
    // The kitchen hears of it from its ticket; here the order comes to another total.
    send(
        event.orderId(),
        event.locationId(),
        OrderChange.Type.PAYMENT,
        Optional.empty(),
        clock.instant());
  }

  @EventListener
  void onCourseSent(CourseSent event) {
    // As above: the tills read the order again.
    send(
        event.orderId(),
        event.locationId(),
        OrderChange.Type.PAYMENT,
        Optional.empty(),
        clock.instant());
  }

  @EventListener
  void onOrderRefunded(OrderRefunded event) {
    send(
        event.orderId(),
        event.locationId(),
        OrderChange.Type.PAYMENT,
        Optional.empty(),
        clock.instant());
  }

  @EventListener
  void onOrderTimeChanged(OrderTimeChanged event) {
    send(
        event.orderId(),
        event.locationId(),
        OrderChange.Type.TIME,
        Optional.empty(),
        clock.instant());
  }

  @EventListener
  void onOrderDeliveryChanged(OrderDeliveryChanged event) {
    send(
        new OrderChange(
            event.orderId(),
            event.locationId(),
            OrderChange.Type.DELIVERY,
            Optional.empty(),
            Optional.empty(),
            Optional.of(event.deliveryStatus()),
            event.changedAt()));
  }

  @EventListener
  void onKitchenTicketChanged(KitchenTicketChanged event) {
    send(
        event.orderId(),
        event.locationId(),
        OrderChange.Type.KITCHEN,
        Optional.empty(),
        clock.instant());
  }

  @EventListener
  void onCallChanged(CallChange change) {
    send(change);
  }

  private void send(
      UUID orderId,
      UUID locationId,
      OrderChange.Type type,
      Optional<OrderStatus> status,
      Instant at) {
    send(
        new OrderChange(orderId, locationId, type, status, Optional.empty(), Optional.empty(), at));
  }

  private void send(LiveChange change) {
    updates.send(
        json.writeValueAsString(OrderChangeMessage.about(TenantContext.require(), change)));
  }
}

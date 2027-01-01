package dev.manish.dishpatch.delivery.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.order.DeliveryStatus;
import dev.manish.dishpatch.order.OrderDeliveryChanged;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderPaidAtTill;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.order.OrderTimeChanged;
import dev.manish.dishpatch.order.OrderView;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Asks for a driver when the restaurant takes a delivery order on, and calls the driver off when it
 * is cancelled (KAN-150). Each request is a task scheduled in the caller's transaction (ADR 0013),
 * so a rolled-back change asks for nothing. A location that has not turned DoorDash on delivers as
 * it always has.
 */
@Service
public class DeliveryRequests {

  private final SchedulerClient scheduler;
  private final LocationIntegrations integrations;
  private final OrderLookup orders;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param scheduler db-scheduler's client
   * @param integrations tells whether a location turned DoorDash on
   * @param orders reads orders
   * @param clock the time source
   */
  DeliveryRequests(
      SchedulerClient scheduler,
      LocationIntegrations integrations,
      OrderLookup orders,
      Clock clock) {
    this.scheduler = scheduler;
    this.integrations = integrations;
    this.orders = orders;
    this.clock = clock;
  }

  /**
   * Books a driver when the order is accepted, or for a later order when the kitchen starts it, and
   * cancels the booking when the order is cancelled. There is one booking task per order, so a
   * repeated event adds nothing.
   *
   * @param event the status change
   */
  @EventListener
  public void onOrderStatusChanged(OrderStatusChanged event) {
    if (event.undone()) {
      return;
    }
    if (event.to() == OrderStatus.CANCELLED) {
      if (event.from() != OrderStatus.PENDING) {
        orders
            .find(event.orderId())
            .filter(OrderView::isDelivery)
            .ifPresent(order -> cancel(order.id()));
      }
    } else if (event.from() == OrderStatus.PENDING) {
      if (integrations.isOn(event.locationId(), IntegrationProvider.DOORDASH)) {
        orders.find(event.orderId()).filter(DeliveryDispatch::isDue).ifPresent(this::dispatch);
      }
    } else if (event.to() == OrderStatus.PREPARING || event.to() == OrderStatus.READY) {
      moveDispatch(event.orderId(), clock.instant());
    }
  }

  /**
   * Books a driver for a delivery that staff took at a till (KAN-488): the location has accepted it
   * already, and it is due once the guest has paid. One that staff sent out unpaid is theirs.
   *
   * @param event the payment
   */
  @EventListener
  public void onOrderPaidAtTill(OrderPaidAtTill event) {
    if (integrations.isOn(event.locationId(), IntegrationProvider.DOORDASH)) {
      orders.find(event.orderId()).filter(DeliveryDispatch::isDue).ifPresent(this::dispatch);
    }
  }

  /**
   * Moves the booking still to be made when staff move its order to another time.
   *
   * @param event the order's new time
   */
  @EventListener
  public void onOrderTimeChanged(OrderTimeChanged event) {
    orders
        .find(event.orderId())
        .ifPresent(order -> moveDispatch(event.orderId(), kitchenTime(order)));
  }

  /**
   * Cancels at DoorDash when a booking failed and its order was cancelled meanwhile: the answer may
   * have been lost after DoorDash booked a driver, and the booking task is over.
   *
   * @param event the delivery's new status
   */
  @EventListener
  public void onDeliveryChanged(OrderDeliveryChanged event) {
    if (DeliveryStatus.FAILED.name().equals(event.deliveryStatus())) {
      orders
          .find(event.orderId())
          .filter(order -> order.status() == OrderStatus.CANCELLED)
          .ifPresent(order -> scheduleCancel(order.id()));
    }
  }

  private void dispatch(OrderView order) {
    scheduler.scheduleIfNotExists(
        DeliveryTask.DISPATCH
            .instance(order.id().toString())
            .data(DeliveryTask.of(order.id()))
            .scheduledTo(kitchenTime(order)));
  }

  private void cancel(UUID orderId) {
    // A booking whose answer was lost waits for its next try; it settles the cancelled order now.
    moveDispatch(orderId, clock.instant());
    scheduleCancel(orderId);
  }

  private void scheduleCancel(UUID orderId) {
    scheduler.scheduleIfNotExists(
        DeliveryTask.CANCEL
            .instance(orderId.toString())
            .data(DeliveryTask.of(orderId))
            .scheduledTo(clock.instant()));
  }

  private void moveDispatch(UUID orderId, Instant at) {
    scheduler.tryReschedule(
        DeliveryTask.DISPATCH.instanceId(orderId.toString()), at, DeliveryTask.of(orderId));
  }

  private Instant kitchenTime(OrderView order) {
    Instant now = clock.instant();
    return order.kitchenAt().filter(now::isBefore).orElse(now);
  }
}

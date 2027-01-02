package dev.manish.dishpatch.delivery.application;

import dev.manish.dishpatch.delivery.domain.Delivery;
import dev.manish.dishpatch.delivery.infrastructure.DeliveryRepository;
import dev.manish.dishpatch.order.DeliveredOrders;
import dev.manish.dishpatch.order.DeliveryStatus;
import dev.manish.dishpatch.order.OrderDeliveries;
import dev.manish.dishpatch.order.OrderDelivery;
import dev.manish.dishpatch.order.OrderDeliveryChanged;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.shared.Money;
import java.time.Clock;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Saves deliveries. Each change of status publishes {@link OrderDeliveryChanged} and moves the
 * order along in the same transaction, so the two never disagree. The calls to DoorDash happen
 * between these transactions, never inside one.
 */
@Service
@EnableConfigurationProperties(DeliveryProperties.class)
public class DeliveryRecords implements OrderDeliveries {

  /** Why the system moved an order, in its history. */
  static final String REPORTED_BY_DOORDASH = "Reported by DoorDash.";

  private final DeliveryRepository deliveries;
  private final DeliveredOrders orders;
  private final ApplicationEventPublisher events;
  private final Clock clock;
  private final DeliveryProperties properties;

  /**
   * Creates the service.
   *
   * @param deliveries reads and saves deliveries
   * @param orders moves orders along as they are delivered
   * @param events publishes the changes
   * @param clock dates them
   * @param properties when staff are told what a delivery costs
   */
  DeliveryRecords(
      DeliveryRepository deliveries,
      DeliveredOrders orders,
      ApplicationEventPublisher events,
      Clock clock,
      DeliveryProperties properties) {
    this.deliveries = deliveries;
    this.orders = orders;
    this.events = events;
    this.clock = clock;
    this.properties = properties;
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<OrderDelivery> find(UUID orderId) {
    return deliveries
        .findByOrderId(orderId)
        .map(delivery ->
            new OrderDelivery(
                delivery.getStatus(),
                delivery.getTrackingUrl(),
                delivery.getPickupAt(),
                delivery.getDropoffAt(),
                delivery.getSupportReference(),
                delivery.getProblem().or(() -> delivery.costWarning(properties.feeAlertMargin())),
                delivery.getFee(),
                delivery.getTip()));
  }

  @Override
  @Transactional
  public void removeTracking(Collection<UUID> orderIds) {
    // One by one: this is one person's orders at one restaurant.
    for (UUID orderId : orderIds) {
      deliveries.findByOrderId(orderId).ifPresent(Delivery::removeTracking);
    }
  }

  /**
   * An order's delivery.
   *
   * @param orderId the order
   * @return the delivery, or empty when it has none
   */
  @Transactional(readOnly = true)
  Optional<Delivery> forOrder(UUID orderId) {
    return deliveries.findByOrderId(orderId);
  }

  /**
   * One delivery.
   *
   * @param deliveryId the delivery
   * @return the delivery, or empty when the tenant has none with this id
   */
  @Transactional(readOnly = true)
  Optional<Delivery> byId(UUID deliveryId) {
    return deliveries.findById(deliveryId);
  }

  /**
   * Saves a delivery that is about to be booked.
   *
   * @param locationId the order's location
   * @param orderId the order
   * @param guestFee the delivery fee its guest paid
   * @return the delivery, whose id DoorDash is given
   */
  @Transactional
  Delivery request(UUID locationId, UUID orderId, Money guestFee) {
    Delivery saved = deliveries.saveAndFlush(new Delivery(locationId, orderId, guestFee));
    publish(saved);
    return saved;
  }

  /**
   * Changes a delivery.
   *
   * @param deliveryId the delivery
   * @param change what to change
   * @return the delivery after the change
   */
  @Transactional
  Delivery change(UUID deliveryId, Consumer<Delivery> change) {
    Delivery delivery = deliveries.findById(deliveryId).orElseThrow();
    DeliveryStatus before = delivery.getStatus();
    change.accept(delivery);
    Delivery saved = deliveries.saveAndFlush(delivery);
    if (saved.getStatus() != before) {
      publish(saved);
      moveOrder(saved);
    }
    return saved;
  }

  private void moveOrder(Delivery delivery) {
    switch (delivery.getStatus()) {
      case PICKED_UP, DRIVER_AT_DROPOFF ->
          orders.advance(delivery.getOrderId(), OrderStatus.OUT_FOR_DELIVERY, REPORTED_BY_DOORDASH);
      case DELIVERED ->
          orders.advance(delivery.getOrderId(), OrderStatus.DELIVERED, REPORTED_BY_DOORDASH);
      default -> {
        // Nothing for the customer yet, or for staff to decide.
      }
    }
  }

  private void publish(Delivery delivery) {
    events.publishEvent(
        new OrderDeliveryChanged(
            delivery.getOrderId(),
            delivery.getLocationId(),
            delivery.getStatus().name(),
            clock.instant()));
  }
}

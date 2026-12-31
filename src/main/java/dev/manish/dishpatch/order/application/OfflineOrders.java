package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.application.Checkout.SoldOffline;
import dev.manish.dishpatch.order.application.CheckoutPricing.PricedAsSold;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.TakenOffline;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Orders that a till took while it had no connection (KAN-382). The food was sold and the guest has
 * left, so the order is taken as it was sold: once, at its own time and at its own prices, with a
 * flag for a manager when the menu asks for something else.
 */
@Component
class OfflineOrders {

  /** How long a till may keep an order before it is sent; older sales are in closed books. */
  static final Duration KEPT = Duration.ofDays(30);

  private final OrderRepository orders;
  private final ApplicationEventPublisher events;

  /**
   * Creates the component.
   *
   * @param orders finds an order that arrived before
   * @param events publishes the audit event
   */
  OfflineOrders(OrderRepository orders, ApplicationEventPublisher events) {
    this.orders = orders;
    this.events = events;
  }

  /**
   * The order as an earlier request brought it, whoever sent that one and however long ago.
   *
   * @param locationId the location
   * @param offline the till's order
   * @return the order's id, or empty when it is new
   */
  Optional<UUID> arrived(UUID locationId, SoldOffline offline) {
    return orders
        .findByLocationIdAndTakenOfflineTillOrderId(locationId, offline.id())
        .map(Order::getId);
  }

  /**
   * When the order was placed: when the till took it, and never later than now, since a till's
   * clock may run ahead.
   *
   * @param offline the till's order
   * @param now the current time
   * @return the time
   * @throws DomainException with {@link OrderErrorCode#OFFLINE_ORDER_TOO_OLD}
   */
  static Instant placedAt(SoldOffline offline, Instant now) {
    if (offline.takenAt().isBefore(now.minus(KEPT))) {
      throw new DomainException(
          OrderErrorCode.OFFLINE_ORDER_TOO_OLD,
          "Orders are taken in for %d days after they were made".formatted(KEPT.toDays()));
    }
    return offline.takenAt().isAfter(now) ? now : offline.takenAt();
  }

  /**
   * What is kept about how the order arrived.
   *
   * @param offline the till's order
   * @param priced the order by today's menu and as it was sold
   * @param now the current time
   * @return the times and totals
   */
  static TakenOffline taken(SoldOffline offline, PricedAsSold priced, Instant now) {
    BigDecimal menu = priced.menuTotal().amount();
    BigDecimal sold = priced.sold().fees().breakdown().charge().amount();
    boolean differs = offline.total().compareTo(menu) != 0 || offline.total().compareTo(sold) != 0;
    return new TakenOffline(offline.id(), offline.number(), now, offline.total(), menu, differs);
  }

  /**
   * Writes the order, unless another request is writing the same one now.
   *
   * @param write writes it
   * @return the order's id
   * @throws DomainException with {@link OrderErrorCode#OFFLINE_ORDER_IN_USE}
   */
  static UUID once(Supplier<UUID> write) {
    return UniqueConstraints.save(
        write,
        "uq_orders_tenant_id_till_order_id",
        () ->
            new DomainException(
                OrderErrorCode.OFFLINE_ORDER_IN_USE,
                "Another request is saving this order. Send it again."));
  }

  /**
   * Records in the audit log an order that was sold at another price than the menu's.
   *
   * @param orderId the order
   * @param staffId who sent it
   * @param taken its totals
   */
  void audit(UUID orderId, UUID staffId, TakenOffline taken) {
    if (taken.priceDiffers()) {
      events.publishEvent(
          new AuditEvent(
                  "OFFLINE_ORDER_PRICE_DIFFERS",
                  AuditEvent.Outcome.SUCCESS,
                  staffId,
                  "order",
                  orderId.toString())
              .withDetail(
                  "%s: the till showed %s, the menu asked for %s"
                      .formatted(
                          taken.number(),
                          taken.tillTotal().toPlainString(),
                          taken.menuTotal().toPlainString())));
    }
  }
}

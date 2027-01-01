package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderStatusChange;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.OrderStatusChangeRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes a new order with its lines and first status history entry, and publishes {@link
 * OrderPlaced} in the same transaction. Checkout (KAN-193) calls it after checking the cart and
 * reserving the coupon, in its own transaction.
 */
@Service
public class OrderPlacement {

  private final OrderRepository orders;
  private final OrderStatusChangeRepository history;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param orders saves orders
   * @param history writes the first status history entry
   * @param events publishes {@link OrderPlaced}
   */
  OrderPlacement(
      OrderRepository orders,
      OrderStatusChangeRepository history,
      ApplicationEventPublisher events) {
    this.orders = orders;
    this.history = history;
    this.events = events;
  }

  /**
   * Writes a priced, checked order.
   *
   * @param order everything the order is written from
   * @return the saved order
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Order place(NewOrder order) {
    Order saved = orders.saveAndFlush(Order.place(order));
    history.save(OrderStatusChange.placed(saved.getId(), saved.getPlacedAt()));
    events.publishEvent(
        new OrderPlaced(
            saved.getId(),
            saved.getLocationId(),
            saved.getPlacedAt(),
            saved.getSource().channel(),
            OrderViews.payment(saved) == OrderView.Payment.AWAITING_CARD_PAYMENT));
    return saved;
  }
}

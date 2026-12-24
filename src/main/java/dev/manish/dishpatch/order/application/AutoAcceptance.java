package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.OrderPaid;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Accepts a card order once its payment is recorded, at locations that accept orders automatically
 * (KAN-306). {@link Checkout} accepts the orders that need no online payment.
 *
 * <p>It runs at the end of the transaction that recorded the payment, so both commit together or
 * not at all. By then the abandoned-order job has moved an order it recovered straight to preparing
 * (KAN-108), and such an order is left as it is.
 */
@Component
class AutoAcceptance {

  private final OrderStatuses statuses;

  /**
   * Creates the listener.
   *
   * @param statuses accepts the order
   */
  AutoAcceptance(OrderStatuses statuses) {
    this.statuses = statuses;
  }

  /**
   * Accepts the order whose payment arrived. A repeated payment report publishes no event, and an
   * order that already moved is left alone.
   *
   * @param event the payment
   */
  @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
  void onOrderPaid(OrderPaid event) {
    statuses.acceptAutomatically(event.orderId());
  }
}

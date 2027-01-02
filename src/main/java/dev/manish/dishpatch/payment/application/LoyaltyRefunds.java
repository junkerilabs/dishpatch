package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.loyalty.LoyaltyOrders;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.RefundSucceeded;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Takes back the loyalty points of a refunded order (BR-015, ADR 0018). It listens in the
 * transaction that settles the refund, so the order's money and its points change together, for a
 * refund made in Dishpatch and for one the payment provider reports. Loyalty never listens to
 * payment events itself (ADR 0002); this module calls it.
 */
@Component
class LoyaltyRefunds {

  private final LoyaltyOrders loyalty;

  private final PayableOrders orders;

  /**
   * Creates the listener.
   *
   * @param loyalty takes back what the order earned and, on a full refund, gives back what it spent
   * @param orders tells how much of the order went back
   */
  LoyaltyRefunds(LoyaltyOrders loyalty, PayableOrders orders) {
    this.loyalty = loyalty;
    this.orders = orders;
  }

  /**
   * Takes back the refunded share of what the order earned; a full refund also gives back the
   * points it spent. A repeat of the same refund moves nothing more.
   *
   * @param event the refund that succeeded
   */
  @EventListener
  void onRefundSucceeded(RefundSucceeded event) {
    orders
        .refundable(event.orderId())
        .ifPresent(order ->
            loyalty.refund(
                event.orderId(), event.refundId(), order.refundedShare(), event.paidBackInFull()));
  }
}

package dev.manish.dishpatch.order;

import java.util.UUID;

/** Moves an order along as the provider's driver delivers it (KAN-151). */
public interface DeliveredOrders {

  /**
   * Moves an order to a status when its state machine allows it, in the caller's transaction. An
   * order that is already there or past it, such as one staff moved themselves, and a cancelled one
   * stay as they are.
   *
   * @param orderId the order
   * @param to {@link OrderStatus#OUT_FOR_DELIVERY} or {@link OrderStatus#DELIVERED}
   * @param reason why, kept in the order's history
   */
  void advance(UUID orderId, OrderStatus to, String reason);
}

package dev.manish.dishpatch.order;

import dev.manish.dishpatch.pricing.RefundableOrder;
import java.util.Optional;
import java.util.UUID;

/** Reads orders for the payment module and records their payments (KAN-111, KAN-112). */
public interface PayableOrders {

  /**
   * An order in the current tenant.
   *
   * @param orderId the order
   * @return the order, or empty when the tenant has no such order
   */
  Optional<PayableOrder> find(UUID orderId);

  /**
   * Records that an order's verified payment arrived, so staff can accept it (BR-023). A repeat
   * changes nothing. Runs in the caller's transaction.
   *
   * @param orderId the order
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@link
   *     OrderErrorCode#ORDER_NOT_FOUND}
   */
  void markPaid(UUID orderId);

  /**
   * An order's stored amounts and lines, for working out a refund (KAN-117). Refunds still waiting
   * on the provider are not counted here; the payment module adds them.
   *
   * @param orderId the order
   * @return the order, or empty when the tenant has no such order
   */
  Optional<RefundableOrder> refundable(UUID orderId);
}

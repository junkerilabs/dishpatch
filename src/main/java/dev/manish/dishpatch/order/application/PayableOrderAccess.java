package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.domain.PaymentStatus;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.pricing.PriceBreakdown;
import dev.manish.dishpatch.pricing.RefundableOrder;
import dev.manish.dishpatch.shared.Money;
import java.util.Currency;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Answers the payment module's questions about orders and records their payments. */
@Service
class PayableOrderAccess implements PayableOrders {

  private final OrderRepository orders;
  private final OrderStatuses statuses;

  /**
   * Creates the adapter.
   *
   * @param orders reads orders
   * @param statuses records payments
   */
  PayableOrderAccess(OrderRepository orders, OrderStatuses statuses) {
    this.orders = orders;
    this.statuses = statuses;
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<PayableOrder> find(UUID orderId) {
    return orders.findById(orderId).map(PayableOrderAccess::payable);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<RefundableOrder> refundable(UUID orderId) {
    return orders.findById(orderId).map(PayableOrderAccess::refundableFrom);
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void markPaid(UUID orderId) {
    statuses.recordPaymentReceived(orderId);
  }

  private static RefundableOrder refundableFrom(Order order) {
    PriceBreakdown parts = order.getBreakdown();
    Currency currency = order.getTotal().currency();
    return new RefundableOrder(
        parts.subtotal(),
        parts.tax(),
        parts.discount(),
        order.getTotal(),
        order.getRefundedAmount(),
        order.getLines().stream()
            .map(line ->
                new RefundableOrder.Line(
                    line.getId(),
                    new Money(line.getUnitPrice(), currency),
                    line.getQuantity(),
                    line.getRefundedQuantity()))
            .toList());
  }

  private static PayableOrder payable(Order order) {
    Optional<UUID> customerId =
        order.getCustomer() instanceof OrderCustomer.SignedIn signedIn
            ? Optional.of(signedIn.userId())
            : Optional.empty();
    PaymentStatus payment = order.getPaymentStatus();
    return new PayableOrder(
        order.getId(),
        order.getLocationId(),
        order.getOrderNumber(),
        customerId,
        order.getStatus(),
        order.getPaymentMethod() == PaymentMethod.ONLINE,
        payment == PaymentStatus.PENDING || payment == PaymentStatus.FAILED,
        order.getTotal());
  }
}

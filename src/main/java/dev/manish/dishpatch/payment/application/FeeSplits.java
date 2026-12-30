package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Where an order's money goes (KAN-356): the platform's fee, what card processing costs, and what
 * the restaurant receives.
 */
@Service
public class FeeSplits {

  private final PayableOrders orders;
  private final PaymentRepository payments;

  /**
   * Creates the service.
   *
   * @param orders reads the order's total and the fees it kept when it was placed
   * @param payments reads what its payment really cost
   */
  FeeSplits(PayableOrders orders, PaymentRepository payments) {
    this.orders = orders;
    this.payments = payments;
  }

  /**
   * An order's split. Until its payment arrives, the fees are those the order kept when it was
   * placed; a cash order has none.
   *
   * @param orderId the order
   * @param staff who is asking
   * @return the split
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} when the order is not at
   *     one of their locations
   */
  @Transactional(readOnly = true)
  public FeeSplit of(UUID orderId, StaffMember staff) {
    PayableOrder order =
        orders
            .find(orderId)
            .filter(found -> staff.worksAt(found.locationId()))
            .orElseThrow(
                () -> new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order."));
    return payments
        .readFirstByOrderIdAndStatusOrderByAttemptDesc(orderId, PaymentStatus.SUCCEEDED)
        .map(payment -> paid(order, payment))
        .orElseGet(() ->
            split(
                order.total(),
                order.dishpatchFee(),
                order.estimatedProcessingFee(),
                order.payableOnline()));
  }

  private static FeeSplit paid(PayableOrder order, Payment payment) {
    return split(
        order.total(),
        payment.getApplicationFee(),
        payment.getActualProcessingFee().orElseGet(payment::getEstimatedProcessingFee),
        payment.isOnline() && payment.getActualProcessingFee().isEmpty());
  }

  private static FeeSplit split(
      Money total, Money platformFee, Money processingFee, boolean estimated) {
    return new FeeSplit(
        total,
        platformFee,
        processingFee,
        estimated,
        total.minus(platformFee).minus(processingFee));
  }

  /**
   * Where an order's money goes, before any refund.
   *
   * @param total what the customer pays
   * @param platformFee what the platform takes
   * @param processingFee what card processing costs
   * @param estimated whether the processor has not reported its fee yet
   * @param restaurantReceives what is left for the restaurant
   */
  public record FeeSplit(
      Money total,
      Money platformFee,
      Money processingFee,
      boolean estimated,
      Money restaurantReceives) {}
}

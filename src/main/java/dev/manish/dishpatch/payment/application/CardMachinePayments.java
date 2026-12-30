package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.idempotency.IdempotentOperation;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequests;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Records at a till what staff charged on the restaurant's own card machine, and what they gave
 * back there. No money moves here and no card number comes in: the machine is the record of both,
 * and the till's drawer has nothing to do with it.
 */
@Service
public class CardMachinePayments {

  private final PayableOrders orders;
  private final PaymentRepository payments;
  private final RefundRequests refundRequests;
  private final RefundSettlement settlement;
  private final IdempotentRequests idempotentRequests;

  /**
   * Creates the service.
   *
   * @param orders reads orders and records their payments
   * @param payments saves payments
   * @param refundRequests works out and records refunds, with the managers' limit
   * @param settlement records a refund on its order
   * @param idempotentRequests answers retried requests
   */
  CardMachinePayments(
      PayableOrders orders,
      PaymentRepository payments,
      RefundRequests refundRequests,
      RefundSettlement settlement,
      IdempotentRequests idempotentRequests) {
    this.orders = orders;
    this.payments = payments;
    this.refundRequests = refundRequests;
    this.settlement = settlement;
    this.idempotentRequests = idempotentRequests;
  }

  /**
   * Records that an order's whole total was charged on the card machine. A retry with the same
   * idempotency key gets the first answer back, and an order is paid once whoever asks at the same
   * moment.
   *
   * @param orderId the order
   * @param reference the slip's number or the card's last four digits, or {@code null}
   * @param staff who charged it, at a till
   * @param idempotencyKey the client's key for this request
   * @return the payment, as first answered
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     PaymentErrorCode#ORDER_ALREADY_PAID} or {@link PaymentErrorCode#CARD_NOT_TAKEN}
   */
  @Transactional
  public IdempotentResponse<CardMachinePayment> take(
      UUID orderId, @Nullable String reference, StaffMember staff, String idempotencyKey) {
    IdempotentRequest request =
        IdempotentRequest.of(
            IdempotentOperation.CREATE_PAYMENT,
            staff.userId().toString(),
            idempotencyKey,
            new PaymentRequest(orderId, reference, true));
    return idempotentRequests.run(
        request,
        HttpStatus.CREATED,
        CardMachinePayment.class,
        () -> record(orderId, reference, staff));
  }

  /**
   * Records what a manager or an owner gave back on the card machine, by the same rules as any
   * refund (KAN-117): a manager up to their limit, an owner above it.
   *
   * @param orderId the order
   * @param ask what was given back
   * @param reason why, kept with the refund
   * @param staff the manager or owner, at a till
   * @param idempotencyKey the client's key for this request
   * @return the settled refund, as first answered
   */
  @Transactional
  public IdempotentResponse<RefundView> refund(
      UUID orderId, RefundAsk ask, String reason, StaffMember staff, String idempotencyKey) {
    IdempotentRequest request =
        IdempotentRequest.of(
            IdempotentOperation.REFUND_ORDER,
            staff.userId().toString(),
            idempotencyKey,
            new RefundRequest(orderId, ask, reason, "CARD_MACHINE"));
    return idempotentRequests.run(
        request,
        HttpStatus.CREATED,
        RefundView.class,
        () ->
            RefundView.of(
                settlement.handedOver(
                    refundRequests.recordOnCardMachine(orderId, ask, reason, staff, till(staff)))));
  }

  private CardMachinePayment record(UUID orderId, @Nullable String reference, StaffMember staff) {
    PayableOrder order =
        orders
            .find(orderId)
            .filter(found -> staff.worksAt(found.locationId()))
            .orElseThrow(
                () -> new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order."));
    if (!order.payableOnline() && !order.awaitingPayment()) {
      throw alreadyPaid();
    }
    if (!orders.payableAtTill(orderId)) {
      throw new DomainException(
          PaymentErrorCode.CARD_NOT_TAKEN,
          "Only an order to be paid at the restaurant is paid on its card machine, and not once it"
              + " was cancelled.");
    }
    Payment payment =
        UniqueConstraints.save(
            () ->
                payments.saveAndFlush(
                    Payment.onCardMachine(
                        orderId,
                        order.locationId(),
                        order.total(),
                        reference,
                        staff.userId(),
                        till(staff))),
            "uq_payments_tenant_id_order_id_attempt",
            CardMachinePayments::alreadyPaid);
    orders.markPaidOnCardMachine(orderId);
    return CardMachinePayment.of(payment);
  }

  private static UUID till(StaffMember staff) {
    return staff.till().orElseThrow(() -> new IllegalStateException("Only a till records this"));
  }

  private static DomainException alreadyPaid() {
    return new DomainException(PaymentErrorCode.ORDER_ALREADY_PAID, "This order was paid already.");
  }

  /**
   * An order's total charged on the restaurant's own card machine.
   *
   * @param id the payment
   * @param orderId the order
   * @param amount what the order came to
   * @param currency the amount's currency
   * @param reference the slip's number or the card's last four digits; absent for none
   * @param takenAt when it was recorded
   */
  public record CardMachinePayment(
      UUID id,
      UUID orderId,
      BigDecimal amount,
      String currency,
      @Nullable String reference,
      Instant takenAt) {

    static CardMachinePayment of(Payment payment) {
      return new CardMachinePayment(
          payment.getId(),
          payment.getOrderId(),
          payment.getAmount().amount(),
          payment.getAmount().currency().getCurrencyCode(),
          payment.getCardReference().orElse(null),
          payment.getCreatedAt());
    }
  }

  /** What a payment's idempotency key covers, told from cash with the same key. */
  private record PaymentRequest(UUID orderId, @Nullable String reference, boolean cardMachine) {}

  /** What a refund's idempotency key covers, told from another refund with the same key. */
  private record RefundRequest(UUID orderId, RefundAsk ask, String reason, String way) {}
}

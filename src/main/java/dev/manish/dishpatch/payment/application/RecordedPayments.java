package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderTender;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.order.TillOrder;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.CustomTender;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentProvider;
import dev.manish.dishpatch.payment.domain.Refund;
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
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Records at a till what was paid without cash: what staff charged on the restaurant's own card
 * machine, what a delivery service collected from the guest (KAN-460), and what was paid with one
 * of the location's own ways to pay (KAN-461). It also records what went back. No money moves here
 * and no card number comes in: the machine or the service is the record of both, and the till's
 * drawer has nothing to do with it.
 */
@Service
public class RecordedPayments {

  private final PayableOrders orders;
  private final PaymentRepository payments;
  private final TillLedger ledgers;
  private final CustomTenders tenders;
  private final GiftCardBalances giftCards;
  private final RefundRequests refundRequests;
  private final RefundSettlement settlement;
  private final IdempotentRequests idempotentRequests;

  /**
   * Creates the service.
   *
   * @param orders reads orders and records their payments
   * @param payments saves payments
   * @param ledgers counts the order's payments
   * @param tenders finds the location's own ways to pay
   * @param giftCards puts refunds back on gift cards
   * @param refundRequests works out and records refunds, with the managers' limit
   * @param settlement records a refund on its order
   * @param idempotentRequests answers retried requests
   */
  RecordedPayments(
      PayableOrders orders,
      PaymentRepository payments,
      TillLedger ledgers,
      CustomTenders tenders,
      GiftCardBalances giftCards,
      RefundRequests refundRequests,
      RefundSettlement settlement,
      IdempotentRequests idempotentRequests) {
    this.orders = orders;
    this.payments = payments;
    this.ledgers = ledgers;
    this.tenders = tenders;
    this.giftCards = giftCards;
    this.refundRequests = refundRequests;
    this.settlement = settlement;
    this.idempotentRequests = idempotentRequests;
  }

  /**
   * Records that an order's whole total was paid on the card machine or to a delivery service. A
   * retry with the same idempotency key gets the first answer back, and an order is paid once
   * whoever asks at the same moment.
   *
   * @param orderId the order
   * @param provider the card machine or the delivery service
   * @param reference the slip's number, the card's last four digits or the service's order number,
   *     or {@code null}
   * @param staff who charged or recorded it, at a till
   * @param idempotencyKey the client's key for this request
   * @return the payment, as first answered
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     PaymentErrorCode#ORDER_ALREADY_PAID} or {@link PaymentErrorCode#CARD_NOT_TAKEN}
   */
  @Transactional
  public IdempotentResponse<RecordedPayment> take(
      UUID orderId,
      PaymentProvider provider,
      @Nullable String reference,
      StaffMember staff,
      String idempotencyKey) {
    IdempotentRequest request =
        IdempotentRequest.of(
            IdempotentOperation.CREATE_PAYMENT,
            staff.userId().toString(),
            idempotencyKey,
            provider == PaymentProvider.CARD_MACHINE
                ? new CardRequest(orderId, reference, true)
                : new ServiceRequest(orderId, provider, reference));
    return idempotentRequests.run(
        request,
        HttpStatus.CREATED,
        RecordedPayment.class,
        () -> record(orderId, provider, reference, staff));
  }

  /**
   * Records that an order's whole total was paid with one of the location's own ways to pay, as
   * {@link #take} does.
   *
   * @param orderId the order
   * @param tenderId which way to pay
   * @param reference such as the voucher's number, or {@code null}
   * @param staff who recorded it, at a till
   * @param idempotencyKey the client's key for this request
   * @return the payment, as first answered
   * @throws DomainException as {@link #take} does, or with {@link
   *     PaymentErrorCode#CUSTOM_TENDER_NOT_OFFERED}
   */
  @Transactional
  public IdempotentResponse<RecordedPayment> takeCustom(
      UUID orderId,
      UUID tenderId,
      @Nullable String reference,
      StaffMember staff,
      String idempotencyKey) {
    IdempotentRequest request =
        IdempotentRequest.of(
            IdempotentOperation.CREATE_PAYMENT,
            staff.userId().toString(),
            idempotencyKey,
            new CustomRequest(orderId, tenderId, reference));
    return idempotentRequests.run(
        request,
        HttpStatus.CREATED,
        RecordedPayment.class,
        () -> {
          TillOrder order = payable(orderId, staff);
          CustomTender tender = tenders.offered(tenderId, order.locationId());
          RecordedPayment recorded =
              save(
                  Payment.customTender(
                      orderId,
                      order.locationId(),
                      tender,
                      order.total(),
                      reference,
                      staff.userId(),
                      till(staff)));
          orders.markPaidWithCustomTender(orderId, tenderId, tender.getName());
          return recorded;
        });
  }

  /**
   * Records what a manager or an owner gave back on the card machine or on the location's own way
   * to pay, or what the delivery service gave back, by the same rules as any refund (KAN-117): a
   * manager up to their limit, an owner above it.
   *
   * @param orderId the order
   * @param way where the money went back
   * @param ask what was given back
   * @param reason why, kept with the refund
   * @param staff the manager or owner, at a till
   * @param idempotencyKey the client's key for this request
   * @return the settled refund, as first answered
   */
  @Transactional
  public IdempotentResponse<RefundView> refund(
      UUID orderId,
      Way way,
      RefundAsk ask,
      String reason,
      StaffMember staff,
      String idempotencyKey) {
    IdempotentRequest request =
        IdempotentRequest.of(
            IdempotentOperation.REFUND_ORDER,
            staff.userId().toString(),
            idempotencyKey,
            new RefundRequest(orderId, ask, reason, way.name()));
    return idempotentRequests.run(
        request,
        HttpStatus.CREATED,
        RefundView.class,
        () -> {
          Refund refund =
              refundRequests.recordOutsideDrawer(
                  orderId, way::covers, ask, reason, staff, till(staff));
          giftCards.putBack(payments.findById(refund.getPaymentId()).orElseThrow(), refund, staff);
          return RefundView.of(settlement.handedOver(refund));
        });
  }

  private RecordedPayment record(
      UUID orderId, PaymentProvider provider, @Nullable String reference, StaffMember staff) {
    TillOrder order = payable(orderId, staff);
    RecordedPayment recorded =
        save(
            Payment.outsideDrawer(
                orderId,
                order.locationId(),
                provider,
                order.total(),
                reference,
                staff.userId(),
                till(staff)));
    orders.markPaidWithoutCash(orderId, CashPayments.type(provider));
    return recorded;
  }

  /** An order that a till may still record a payment for. */
  private TillOrder payable(UUID orderId, StaffMember staff) {
    TillOrder order =
        CashPayments.requireWhole(
            orders
                .lockForTill(orderId)
                .filter(found -> staff.worksAt(found.locationId()))
                .orElseThrow(
                    () -> new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order.")));
    if (!order.payable()) {
      throw new DomainException(
          PaymentErrorCode.CARD_NOT_TAKEN,
          "A till records this only for an order to be paid at the restaurant, and not once it was"
              + " cancelled.");
    }
    ledgers.requireNoneOnReader(orderId);
    return order;
  }

  private RecordedPayment save(Payment payment) {
    return RecordedPayment.of(
        UniqueConstraints.save(
            () ->
                payments.saveAndFlush(
                    payment.asPart(ledgers.read(payment.getOrderId()).nextAttempt(), Map.of())),
            "uq_payments_tenant_id_order_id_attempt",
            RecordedPayments::alreadyPaid));
  }

  private static UUID till(StaffMember staff) {
    return staff.till().orElseThrow(() -> new IllegalStateException("Only a till records this"));
  }

  private static DomainException alreadyPaid() {
    return new DomainException(PaymentErrorCode.ORDER_ALREADY_PAID, "This order was paid already.");
  }

  /**
   * An order's total that was paid without cash.
   *
   * @param id the payment
   * @param orderId the order
   * @param type what it was paid with
   * @param amount what the order came to
   * @param currency the amount's currency
   * @param reference the slip's number, the card's last four digits, the delivery service's order
   *     number or such as a voucher's; absent for none
   * @param takenAt when it was recorded
   */
  public record RecordedPayment(
      UUID id,
      UUID orderId,
      OrderTender.Type type,
      BigDecimal amount,
      String currency,
      @Nullable String reference,
      Instant takenAt) {

    static RecordedPayment of(Payment payment) {
      return new RecordedPayment(
          payment.getId(),
          payment.getOrderId(),
          CashPayments.type(payment.getProvider()),
          payment.getAmount().amount(),
          payment.getAmount().currency().getCurrencyCode(),
          payment.getReference().orElse(null),
          payment.getCreatedAt());
    }
  }

  /** Where money that is given back outside a till's drawer goes back. */
  public enum Way {
    /** On the restaurant's own card machine. */
    CARD_MACHINE,
    /** From the delivery service that the guest paid. */
    DELIVERY_SERVICE,
    /** On the location's own way to pay, such as back onto a voucher. */
    CUSTOM_TENDER,
    /** With a gift card, which gets the money back here and now. */
    GIFT_CARD;

    private boolean covers(PaymentProvider provider) {
      return switch (this) {
        case CARD_MACHINE -> provider == PaymentProvider.CARD_MACHINE;
        case DELIVERY_SERVICE -> provider.isDeliveryService();
        case CUSTOM_TENDER -> provider == PaymentProvider.CUSTOM_TENDER;
        case GIFT_CARD -> provider == PaymentProvider.GIFT_CARD;
      };
    }
  }

  /** What a card payment's idempotency key covers, told from cash with the same key. */
  private record CardRequest(UUID orderId, @Nullable String reference, boolean cardMachine) {}

  /** What the idempotency key of a payment to a delivery service covers. */
  private record ServiceRequest(
      UUID orderId, PaymentProvider provider, @Nullable String reference) {}

  /** What the idempotency key of a payment with the location's own way to pay covers. */
  private record CustomRequest(UUID orderId, UUID tenderId, @Nullable String reference) {}

  /** What a refund's idempotency key covers, told from another refund with the same key. */
  private record RefundRequest(UUID orderId, RefundAsk ask, String reason, String way) {}
}

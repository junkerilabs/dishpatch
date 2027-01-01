package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderTender;
import dev.manish.dishpatch.order.OrderTenders;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.order.TillOrder;
import dev.manish.dishpatch.order.TillWay;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.application.TillLedger.Entry;
import dev.manish.dishpatch.payment.application.TillLedger.Ledger;
import dev.manish.dishpatch.payment.domain.DrawerSession;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentProvider;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundKind;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.idempotency.IdempotentOperation;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequests;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Takes an order's total in cash at a till and gives cash back (KAN-375). Either belongs to the
 * till's open drawer session, which is locked first, so the cash in the drawer is always what its
 * payments and refunds say.
 */
@Service
public class CashPayments implements OrderTenders {

  private final DrawerSessions drawers;
  private final PayableOrders orders;
  private final PaymentRepository payments;
  private final TillLedger ledgers;
  private final RefundRequests refundRequests;
  private final RefundSettlement settlement;
  private final IdempotentRequests idempotentRequests;

  /**
   * Creates the service.
   *
   * @param drawers finds the till's open drawer
   * @param orders reads orders and records their payments
   * @param payments saves payments
   * @param ledgers reads what was paid and went back
   * @param refundRequests works out and records refunds, with the managers' limit
   * @param settlement records a refund on its order
   * @param idempotentRequests answers retried requests
   */
  CashPayments(
      DrawerSessions drawers,
      PayableOrders orders,
      PaymentRepository payments,
      TillLedger ledgers,
      RefundRequests refundRequests,
      RefundSettlement settlement,
      IdempotentRequests idempotentRequests) {
    this.drawers = drawers;
    this.orders = orders;
    this.payments = payments;
    this.ledgers = ledgers;
    this.refundRequests = refundRequests;
    this.settlement = settlement;
    this.idempotentRequests = idempotentRequests;
  }

  /**
   * Takes an order's whole total in cash. A retry with the same idempotency key gets the first
   * answer back, and an order is paid once whoever asks at the same moment.
   *
   * @param orderId the order
   * @param given what the guest handed over
   * @param staff who takes it, at a till
   * @param idempotencyKey the client's key for this request
   * @return the payment, as first answered
   * @throws DomainException with {@link PaymentErrorCode#DRAWER_NOT_OPEN}, {@link
   *     OrderErrorCode#ORDER_NOT_FOUND}, {@link PaymentErrorCode#ORDER_ALREADY_PAID}, {@link
   *     PaymentErrorCode#CASH_NOT_TAKEN} or {@link PaymentErrorCode#CASH_TOO_LITTLE}
   */
  @Transactional
  public IdempotentResponse<CashPayment> take(
      UUID orderId, BigDecimal given, StaffMember staff, String idempotencyKey) {
    IdempotentRequest request =
        IdempotentRequest.of(
            IdempotentOperation.CREATE_PAYMENT,
            staff.userId().toString(),
            idempotencyKey,
            new PaymentRequest(orderId, given));
    return idempotentRequests.run(
        request, HttpStatus.CREATED, CashPayment.class, () -> record(orderId, given, staff));
  }

  /**
   * Gives cash back on an order that was paid in cash, by the same rules as a card refund
   * (KAN-117): a manager up to their limit, an owner above it.
   *
   * @param orderId the order
   * @param ask what to give back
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
            new RefundRequest(orderId, ask, reason, true));
    return idempotentRequests.run(
        request,
        HttpStatus.CREATED,
        RefundView.class,
        () -> {
          DrawerSession drawer = drawers.lockOpen(staff);
          Refund refund = refundRequests.recordInCash(orderId, ask, reason, staff, drawer);
          drawers.used(drawer);
          return RefundView.of(settlement.handedOver(refund));
        });
  }

  @Override
  @Transactional(readOnly = true)
  public List<OrderTender> find(UUID orderId) {
    Ledger ledger = ledgers.read(orderId);
    Map<UUID, Entry> byId =
        ledger.entries().stream()
            .collect(Collectors.toMap(entry -> entry.payment().getId(), Function.identity()));
    Map<UUID, Money> onCards = ledgers.leftOnCards(ledger.entries());
    return Stream.concat(
            ledger.entries().stream()
                .filter(entry -> entry.payment().getStatus() == PaymentStatus.SUCCEEDED)
                .map(entry -> paid(entry, byId, onCards)),
            ledger.back().stream()
                .filter(refund -> refund.getDeviceId().isPresent())
                .map(refund -> givenBack(refund, byId.get(refund.getPaymentId()))))
        .toList();
  }

  private CashPayment record(UUID orderId, BigDecimal given, StaffMember staff) {
    // First of all: whoever waited here reads the order as the one before them left it.
    final DrawerSession drawer = drawers.lockOpen(staff);
    TillOrder order =
        requireWhole(
            orders
                .lockForTill(orderId)
                .filter(found -> staff.worksAt(found.locationId()))
                .orElseThrow(
                    () -> new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order.")));
    if (!order.payable()) {
      throw new DomainException(
          PaymentErrorCode.CASH_NOT_TAKEN,
          "Only an order to be paid at the restaurant takes cash, and not once it was cancelled.");
    }
    ledgers.requireNoneOnReader(orderId);
    Money cash = new Money(given, order.total().currency());
    if (order.total().isGreaterThan(cash)) {
      throw new DomainException(
          PaymentErrorCode.CASH_TOO_LITTLE,
          "The order comes to %s %s, which is more than the guest gave."
              .formatted(
                  order.total().amount().toPlainString(),
                  order.total().currency().getCurrencyCode()));
    }
    Payment payment =
        UniqueConstraints.save(
            () ->
                payments.saveAndFlush(
                    Payment.cash(orderId, order.total(), cash, staff.userId(), drawer)
                        .asPart(ledgers.read(orderId).nextAttempt(), Map.of())),
            "uq_payments_tenant_id_order_id_attempt",
            CashPayments::alreadyPaid);
    orders.markPaidInCash(orderId);
    drawers.used(drawer);
    return CashPayment.of(payment);
  }

  /**
   * Refuses to take the whole total of an order that is paid, all or a part of it.
   *
   * @param order the order, locked
   * @return the order
   */
  static TillOrder requireWhole(TillOrder order) {
    if (order.paid()) {
      throw alreadyPaid();
    }
    if (order.held().amount().signum() > 0) {
      throw new DomainException(
          PaymentErrorCode.ORDER_PART_PAID,
          "A part of this order is paid, and %s is left. Update this till to take the rest."
              .formatted(order.due().amount().toPlainString()));
    }
    return order;
  }

  private static DomainException alreadyPaid() {
    return new DomainException(PaymentErrorCode.ORDER_ALREADY_PAID, "This order was paid already.");
  }

  /** What a payment recorded at a till was made with. */
  static OrderTender.Type type(PaymentProvider provider) {
    return switch (provider) {
      case CASH -> OrderTender.Type.CASH;
      case CARD_MACHINE -> OrderTender.Type.CARD;
      case GRUBHUB -> OrderTender.Type.GRUBHUB;
      case DOORDASH -> OrderTender.Type.DOORDASH;
      case UBER_EATS -> OrderTender.Type.UBER_EATS;
      case CUSTOM_TENDER -> OrderTender.Type.CUSTOM_TENDER;
      case GIFT_CARD -> OrderTender.Type.GIFT_CARD;
      case CARD_READER -> OrderTender.Type.CARD_READER;
      case STRIPE -> throw new IllegalArgumentException("No till takes online payments");
    };
  }

  private static OrderTender paid(Entry entry, Map<UUID, Entry> byId, Map<UUID, Money> onCards) {
    Payment payment = entry.payment();
    return new OrderTender(
        payment.getId(),
        OrderTender.Kind.PAYMENT,
        entry.way().type(),
        entry.tenderName(),
        payment.getAmount(),
        payment.getTip(),
        payment.getCashGiven(),
        payment.getTakenBy().orElseThrow(),
        payment.getDeviceId().orElseThrow(),
        payment.getDrawerSessionId(),
        payment.getReference(),
        payment.getCardApplication(),
        payment.getCreatedAt(),
        Optional.empty(),
        false,
        entry.left(),
        payment.getPaidItems(),
        payment.getCorrectsId().map(byId::get).map(Entry::way).map(TillWay::type),
        Optional.ofNullable(onCards.get(payment.getId())));
  }

  private static OrderTender givenBack(Refund refund, Entry paid) {
    return new OrderTender(
        refund.getId(),
        OrderTender.Kind.REFUND,
        paid.way().type(),
        paid.tenderName(),
        refund.getAmount(),
        Money.zero(refund.getAmount().currency()),
        Optional.empty(),
        refund.getRequestedBy().orElseThrow(),
        refund.getDeviceId().orElseThrow(),
        refund.getDrawerSessionId(),
        Optional.empty(),
        Optional.empty(),
        refund.getCreatedAt(),
        Optional.of(refund.getPaymentId()),
        refund.getKind() == RefundKind.DIFFERENCE,
        Money.zero(refund.getAmount().currency()),
        Map.of(),
        Optional.empty(),
        Optional.empty());
  }

  /**
   * An order's total taken in cash.
   *
   * @param id the payment
   * @param orderId the order
   * @param amount what the order came to
   * @param given what the guest handed over
   * @param change what goes back to the guest
   * @param currency the amounts' currency
   * @param drawerSessionId the drawer session the cash belongs to
   * @param takenAt when
   */
  public record CashPayment(
      UUID id,
      UUID orderId,
      BigDecimal amount,
      BigDecimal given,
      BigDecimal change,
      String currency,
      UUID drawerSessionId,
      Instant takenAt) {

    static CashPayment of(Payment payment) {
      Money given = payment.getCashGiven().orElseThrow();
      return new CashPayment(
          payment.getId(),
          payment.getOrderId(),
          payment.getAmount().amount(),
          given.amount(),
          given.minus(payment.getAmount()).amount(),
          given.currency().getCurrencyCode(),
          payment.getDrawerSessionId().orElseThrow(),
          payment.getCreatedAt());
    }
  }

  /** What a payment's idempotency key covers. */
  private record PaymentRequest(UUID orderId, BigDecimal given) {}

  /** What a refund's idempotency key covers, told from a card refund with the same key. */
  private record RefundRequest(UUID orderId, RefundAsk ask, String reason, boolean cash) {}
}

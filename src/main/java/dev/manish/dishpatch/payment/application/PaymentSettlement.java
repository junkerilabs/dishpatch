package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.order.TillOrder;
import dev.manish.dishpatch.payment.PaymentAccountStopped;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentMismatch;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.PaymentVerification;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The one place a provider's report about a payment changes the payment and its order (KAN-112).
 * The webhook handlers and the job that checks abandoned orders both come here, so an order is
 * marked paid only after {@link PaymentVerification} finds the report matches it (BR-023). A report
 * that does not match flags the payment for staff and is audited; the order stays unpaid.
 */
@Service
public class PaymentSettlement {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentSettlement.class);
  private static final String TARGET = "payment";
  static final String CANCELLED_BEFORE_PAYMENT =
      "The order was cancelled before this payment arrived; refund the customer.";

  /** The flag on a payment for an order that another one had paid already. */
  static final String PAID_TWICE =
      "The order was paid already, so this second payment goes back to the card by itself.";

  /** Follows the flag on a payment of the wrong amount. */
  static final String GOES_BACK =
      " The payment goes back to the card by itself, and the order still has to be paid.";

  /** The flag on a payment that was open when its Stripe account was disconnected. */
  static final String ACCOUNT_DISCONNECTED =
      """
      The restaurant's Stripe account was disconnected before this payment ended; check there \
      whether the customer paid.\
      """;

  /** More open payments than any account has at once. */
  private static final int MAX_OPEN = 1000;

  /** The meter counting newly flagged payments, for alerting (KAN-257). */
  static final String FLAGGED_METER = "dishpatch.payments.flagged";

  private final PaymentRepository payments;
  private final PayableOrders orders;
  private final RefundRequests refunds;
  private final TillLedger ledgers;
  private final ApplicationEventPublisher events;
  private final MeterRegistry meters;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param payments reads and saves payments
   * @param orders reads orders and records their payments
   * @param refunds gives back payments for cancelled orders
   * @param ledgers reads how an order is paid at tills
   * @param events publishes audit events
   * @param meters counts newly flagged payments for alerting
   * @param clock dates the flags it raises
   */
  PaymentSettlement(
      PaymentRepository payments,
      PayableOrders orders,
      RefundRequests refunds,
      TillLedger ledgers,
      ApplicationEventPublisher events,
      MeterRegistry meters,
      Clock clock) {
    this.payments = payments;
    this.orders = orders;
    this.refunds = refunds;
    this.ledgers = ledgers;
    this.events = events;
    this.meters = meters;
    this.clock = clock;
  }

  /**
   * Applies a provider's report to the stored payment and, once it succeeded and matches, to its
   * order. A success for an order cancelled first is given back in full (KAN-253), and a success
   * for an attempt ended here as cancelled pays the order but is flagged, since a cancelled payment
   * stays cancelled. Reports may come late, twice or out of order: each one is checked against the
   * current stored state, so a repeat or an older status changes nothing.
   *
   * @param reported the provider's report
   * @return what the report did
   */
  @Transactional
  public Settlement settle(ReportedPayment reported) {
    // Stripe's event and the till that asks Stripe may both bring the news of one payment on a
    // reader. The order's lock makes them take turns, before either reads the payment.
    payments.findOrderOnReader(reported.externalId()).ifPresent(orders::lockForTill);
    Optional<Payment> stored = payments.findByExternalId(reported.externalId());
    if (stored.isEmpty()) {
      LOG.warn("No payment is stored for provider payment {}", reported.externalId());
      return Settlement.UNKNOWN;
    }
    Payment payment = stored.get();
    boolean changed = payment.update(reported.status());
    if (reported.status() != PaymentStatus.SUCCEEDED) {
      payments.saveAndFlush(payment);
      return changed ? Settlement.UPDATED : Settlement.UNCHANGED;
    }
    PayableOrder order = orders.find(payment.getOrderId()).orElseThrow();
    if (payment.isOnReader()) {
      return changed ? settleOnReader(order, payment, reported) : Settlement.UNCHANGED;
    }
    List<PaymentMismatch> mismatches =
        PaymentVerification.mismatches(reported, order, TenantContext.require());
    boolean second = !order.awaitingPayment() && isSecond(payment, changed);
    if (!mismatches.isEmpty()) {
      boolean onlyAmount = mismatches.equals(List.of(PaymentMismatch.AMOUNT));
      if (onlyAmount && second) {
        return sendBack(payment, reported, PAID_TWICE);
      }
      if (onlyAmount && order.awaitingPayment()) {
        return sendBack(payment, reported, PaymentMismatch.describe(mismatches) + GOES_BACK);
      }
      return mismatched(payment, mismatches);
    }
    if (second) {
      return sendBack(payment, reported, PAID_TWICE);
    }
    if (order.isCancelled()) {
      return settleAfterCancel(order, payment, changed);
    }
    if (payment.flagSucceededAfterCancel(clock.instant())) {
      audit("PAYMENT_FLAGGED", AuditEvent.Outcome.FAILURE, payment);
    }
    payments.saveAndFlush(payment);
    if (!order.awaitingPayment()) {
      return Settlement.UNCHANGED;
    }
    orders.markPaid(order.id());
    audit("PAYMENT_RECEIVED", AuditEvent.Outcome.SUCCESS, payment);
    return Settlement.PAID;
  }

  /**
   * Whether a payment arrived for an order that another payment had paid. One that was ended here
   * as cancelled never changes, so only another payment that counts tells it from a repeat.
   */
  private boolean isSecond(Payment payment, boolean changed) {
    if (payment.getStatus() == PaymentStatus.SUCCEEDED) {
      return changed;
    }
    return payment.isCounted()
        && payments
            .readFirstByOrderIdAndStatusOrderByAttemptDesc(
                payment.getOrderId(), PaymentStatus.SUCCEEDED)
            .isPresent();
  }

  /**
   * Gives back all that a payment collected, since it pays for nothing, and tells staff. The order
   * doesn't count it, so the customer may pay it with another attempt. A repeat changes nothing.
   */
  private Settlement sendBack(Payment payment, ReportedPayment reported, String reason) {
    if (!payment.countsForNothing()) {
      return Settlement.UNCHANGED;
    }
    if (payment.flagInFront(reason, clock.instant())) {
      audit("PAYMENT_FLAGGED", AuditEvent.Outcome.FAILURE, payment);
    }
    Payment uncounted = payments.saveAndFlush(payment);
    refunds.sendBackUncounted(
        uncounted,
        ReportedPayment.fromMinorUnits(reported.amountMinor(), reported.currency()),
        reason);
    return Settlement.REFUNDED;
  }

  /**
   * Flags what was still open on a Stripe account that the restaurant disconnected. Stripe answers
   * nothing about it any more, so only staff can see there whether the customer paid.
   *
   * @param event the account that stopped
   */
  @EventListener
  @Transactional
  public void onAccountStopped(PaymentAccountStopped event) {
    if (event.reason() != PaymentAccountStopped.Reason.DISCONNECTED) {
      return;
    }
    payments
        .findByProviderAccountIdAndStatusNotInOrderByCreatedAtDescIdDesc(
            event.accountId(),
            List.of(PaymentStatus.SUCCEEDED, PaymentStatus.CANCELED),
            Limit.of(MAX_OPEN))
        .stream()
        .filter(payment -> payment.flagInFront(ACCOUNT_DISCONNECTED, clock.instant()))
        .forEach(payment -> {
          payments.saveAndFlush(payment);
          audit("PAYMENT_FLAGGED", AuditEvent.Outcome.FAILURE, payment);
        });
  }

  private Settlement mismatched(Payment payment, List<PaymentMismatch> mismatches) {
    if (payment.flag(PaymentMismatch.describe(mismatches), clock.instant())) {
      audit("PAYMENT_FLAGGED", AuditEvent.Outcome.FAILURE, payment);
    }
    payments.saveAndFlush(payment);
    return Settlement.FLAGGED;
  }

  /**
   * A card that a reader charged (KAN-374). It pays the order or a part of it, with the tip that
   * the guest added. When staff changed the order meanwhile, the order has the rest to give back;
   * when they cancelled or refunded it, the whole payment goes back to the card.
   */
  private Settlement settleOnReader(PayableOrder order, Payment payment, ReportedPayment reported) {
    Money tip = ReportedPayment.fromMinorUnits(reported.tipMinor(), payment.getAmount().currency());
    List<PaymentMismatch> mismatches =
        PaymentVerification.mismatches(
            reported, order, payment.getAmount().plus(tip), TenantContext.require());
    if (!mismatches.isEmpty()) {
      return mismatched(payment, mismatches);
    }
    payment.tippedOnReader(tip);
    reported.card().ifPresent(payment::recordCard);
    Payment charged = payments.saveAndFlush(payment);
    audit("PAYMENT_RECEIVED", AuditEvent.Outcome.SUCCESS, charged);
    if (orders.lockForTill(order.id()).filter(TillOrder::adjustable).isEmpty()) {
      refunds.sendBackUncounted(charged);
      audit("PAYMENT_REFUNDED_AFTER_CANCEL", AuditEvent.Outcome.SUCCESS, charged);
      return Settlement.REFUNDED;
    }
    orders.recordTillCharge(order.id(), charged.getAmount(), tip, ledgers.read(order.id()).ways());
    return Settlement.PAID;
  }

  /**
   * A payment that arrived for an order cancelled first, such as one confirmed while the
   * cancellation went through (KAN-253). The money is recorded on the order and given back in full
   * through the refund pipeline. Only when the system cancelled the order, so nobody asked for the
   * refund, is the payment flagged for staff instead. A repeat of a success already recorded
   * changes nothing, so the follow-up of the cancellation and the webhook can both report it.
   */
  private Settlement settleAfterCancel(PayableOrder order, Payment payment, boolean changed) {
    if (!changed && !order.awaitingPayment()) {
      return Settlement.UNCHANGED;
    }
    payments.saveAndFlush(payment);
    if (order.awaitingPayment()) {
      orders.markPaid(order.id());
    }
    if (refunds.refundCancelled(order.id()).isPresent()) {
      audit("PAYMENT_REFUNDED_AFTER_CANCEL", AuditEvent.Outcome.SUCCESS, payment);
      return Settlement.REFUNDED;
    }
    if (payment.flag(CANCELLED_BEFORE_PAYMENT, clock.instant())) {
      audit("PAYMENT_FLAGGED", AuditEvent.Outcome.FAILURE, payment);
      payments.saveAndFlush(payment);
    }
    return Settlement.FLAGGED;
  }

  /**
   * Flags a payment the customer disputed with their bank, so staff can answer the dispute, and
   * audits it (KAN-115). The order keeps its status; a lost dispute is settled as a refund.
   *
   * @param externalId the disputed payment's provider id
   * @param reason the provider's reason code, such as {@code fraudulent}
   * @return {@link Settlement#FLAGGED}, or {@link Settlement#UNKNOWN} when no payment is stored
   */
  @Transactional
  public Settlement dispute(String externalId, String reason) {
    Optional<Payment> stored = payments.findByExternalId(externalId);
    if (stored.isEmpty()) {
      LOG.warn("A dispute names provider payment {}, which is not stored", externalId);
      return Settlement.UNKNOWN;
    }
    Payment payment = stored.get();
    boolean newlyFlagged =
        payment.flagInFront(
            "The customer disputed this payment with their bank (reason: %s).".formatted(reason),
            clock.instant());
    if (newlyFlagged) {
      payments.saveAndFlush(payment);
      audit("PAYMENT_DISPUTED", AuditEvent.Outcome.FAILURE, payment);
    }
    return Settlement.FLAGGED;
  }

  /**
   * Flags a payment of which more went back in Stripe than its order had left.
   *
   * @param paymentId the payment
   * @param reason what staff read
   */
  @Transactional
  public void refundedTooMuch(UUID paymentId, String reason) {
    refundFailed(paymentId, reason);
  }

  /**
   * Flags a payment whose refund did not go through, in front of any flag already open, such as its
   * dispute's, so staff still see it once that one is dealt with (KAN-334).
   *
   * @param paymentId the payment
   * @param reason what staff read
   */
  @Transactional
  public void refundFailed(UUID paymentId, String reason) {
    Payment payment = payments.findById(paymentId).orElseThrow();
    if (payment.flagInFront(reason, clock.instant())) {
      payments.saveAndFlush(payment);
      audit("PAYMENT_FLAGGED", AuditEvent.Outcome.FAILURE, payment);
    }
  }

  private void audit(String action, AuditEvent.Outcome outcome, Payment payment) {
    if ("PAYMENT_FLAGGED".equals(action) || "PAYMENT_DISPUTED".equals(action)) {
      // Alerting hooks onto this counter and the audit row (KAN-257); the queue is where staff
      // work the flag.
      meters.counter(FLAGGED_METER, "outcome", "flagged").increment();
      LOG.atWarn()
          .setMessage("Payment flagged for staff")
          .addKeyValue("paymentId", payment.getId())
          .addKeyValue("orderId", payment.getOrderId())
          .log();
    }
    events.publishEvent(new AuditEvent(action, outcome, null, TARGET, payment.getId().toString()));
  }

  /** What a report did. */
  public enum Settlement {
    /** No payment is stored for it, such as one made outside this application. */
    UNKNOWN,
    /** It repeated what was already known, or reported an older status. */
    UNCHANGED,
    /** It moved the payment to a new status that is not success. */
    UPDATED,
    /** It succeeded, matched the order, and the order is now paid. */
    PAID,
    /**
     * It succeeded for an order that was cancelled or paid first, or with another amount, and a
     * full refund is on its way (KAN-253).
     */
    REFUNDED,
    /**
     * It succeeded but does not match the order, or the order was cancelled first; staff must look.
     */
    FLAGGED
  }
}

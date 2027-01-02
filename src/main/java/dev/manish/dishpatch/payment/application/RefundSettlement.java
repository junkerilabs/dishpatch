package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.order.TillOrder;
import dev.manish.dishpatch.payment.RefundSucceeded;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundKind;
import dev.manish.dishpatch.payment.domain.RefundSource;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.domain.ReportedRefund;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.RefundRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeApplicationFees;
import dev.manish.dishpatch.payment.infrastructure.StripeApplicationFees.FeeReturn;
import dev.manish.dishpatch.pricing.RefundableOrder;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The one place the provider's word on a refund changes the refund and its order (KAN-118).
 * Stripe's answer to the send and its webhooks both come here, in any order and any number of
 * times: the refund only moves on from pending once, so the order records the money exactly once.
 * Whether the customer has everything back is decided here, from the cumulative settled total, not
 * at quote time when other refunds were still pending and might fail (KAN-256); only then is the
 * order marked refunded and its coupon use given back (BR-014). A refund made in the restaurant's
 * Stripe Dashboard is recorded the first time Stripe reports it, matched by Stripe's refund id, and
 * then settles like any other (KAN-224).
 */
@Service
public class RefundSettlement {

  private static final Logger LOG = LoggerFactory.getLogger(RefundSettlement.class);
  private static final String TARGET = "refund";

  private final RefundRepository refunds;
  private final PaymentRepository payments;
  private final StripeApplicationFees fees;
  private final PayableOrders orders;
  private final CouponUsage coupons;
  private final PaymentSettlement paymentFlags;
  private final TillLedger ledgers;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param refunds reads and saves refunds
   * @param payments finds the payment a Stripe Dashboard refund gave back
   * @param fees returns the Dishpatch fee's share of a Stripe Dashboard refund
   * @param orders records refunds on orders
   * @param coupons gives coupon uses back
   * @param paymentFlags shows staff a payment whose refund failed
   * @param ledgers reads how an order is paid at tills
   * @param events publishes audit and refund events
   */
  RefundSettlement(
      RefundRepository refunds,
      PaymentRepository payments,
      StripeApplicationFees fees,
      PayableOrders orders,
      CouponUsage coupons,
      PaymentSettlement paymentFlags,
      TillLedger ledgers,
      ApplicationEventPublisher events) {
    this.refunds = refunds;
    this.payments = payments;
    this.fees = fees;
    this.orders = orders;
    this.coupons = coupons;
    this.paymentFlags = paymentFlags;
    this.ledgers = ledgers;
    this.events = events;
  }

  /**
   * Applies the provider's word on a refund of the current tenant.
   *
   * @param reported what the provider says
   * @return what it did
   */
  @Transactional
  public Outcome settle(ReportedRefund reported) {
    Optional<Refund> stored =
        reported
            .refundId()
            .flatMap(refunds::findById)
            .or(() -> refunds.findByExternalId(reported.externalId()));
    if (stored.isEmpty()) {
      stored = madeInStripe(reported);
    }
    if (stored.isEmpty()) {
      LOG.info("No refund is stored for provider refund {}", reported.externalId());
      return Outcome.UNKNOWN;
    }
    Refund refund = stored.get();
    // Whoever refunds at a till locks the order before its payment, so this does too.
    orders.lockForTill(refund.getOrderId());
    // Take the order's payment lock, the one a refund request holds while it checks what is left,
    // so a request never reads the order's settled total and its pending refunds on either side of
    // this change (KAN-259).
    payments.findFirstByOrderIdAndStatusOrderByAttemptDesc(
        refund.getOrderId(), PaymentStatus.SUCCEEDED);
    if (!isAbout(refund, reported)) {
      // A refund's metadata can be copied to another one, so the id alone proves nothing (KAN-334).
      LOG.warn(
          "Provider refund {} names refund {} but not its payment and amount; ignored",
          reported.externalId(),
          refund.getId());
      audit("REFUND_REPORT_MISMATCHED", AuditEvent.Outcome.FAILURE, refund);
      return Outcome.MISMATCHED;
    }
    refund.recordProviderId(reported.externalId());
    Outcome outcome =
        switch (reported.status()) {
          case SUCCEEDED -> succeed(refund);
          case FAILED -> fail(refund, reported.failureReason());
          case PENDING -> Outcome.UNCHANGED;
        };
    refunds.saveAndFlush(refund);
    return outcome;
  }

  /**
   * Fails a pending refund the provider refused for good, so it never left (KAN-334).
   *
   * @param refundId the refund
   * @param reason the provider's code, such as {@code charge_disputed}
   */
  @Transactional
  public void refused(UUID refundId, String reason) {
    Refund refund = refunds.findById(refundId).orElseThrow();
    orders.lockForTill(refund.getOrderId());
    payments.findFirstByOrderIdAndStatusOrderByAttemptDesc(
        refund.getOrderId(), PaymentStatus.SUCCEEDED);
    fail(refund, Optional.of(reason));
    refunds.saveAndFlush(refund);
  }

  /**
   * Settles a refund whose cash was just handed over at a till (KAN-375). Runs in the transaction
   * that recorded it.
   *
   * @param refund the refund, pending
   * @return the settled refund
   */
  @Transactional(propagation = Propagation.MANDATORY)
  Refund handedOver(Refund refund) {
    succeed(refund);
    return refunds.saveAndFlush(refund);
  }

  /**
   * Whether a report is about a refund: the provider's id is the one already kept, and what went
   * back is this refund's amount from its payment, when the report says so.
   */
  private boolean isAbout(Refund refund, ReportedRefund reported) {
    if (refund.getExternalId().filter(id -> !id.equals(reported.externalId())).isPresent()) {
      return false;
    }
    return reported
        .charged()
        .map(charged ->
            charged.amount().equals(refund.getAmount())
                && payments
                    .findById(refund.getPaymentId())
                    .filter(paid -> charged.paymentIntentId().equals(paid.getExternalId()))
                    .isPresent())
        .orElse(true);
  }

  /**
   * Records a refund made in the restaurant's Stripe Dashboard (KAN-224) the first time Stripe
   * reports it as succeeded, and returns the Dishpatch fee's share of it, since Stripe does not.
   * Only a refund of a payment stored here, with what it gave back, is recorded. A pending refund
   * waits for Stripe's next report, so no fee goes back for a refund that may still fail.
   */
  private Optional<Refund> madeInStripe(ReportedRefund reported) {
    if (reported.refundId().isPresent()
        || reported.charged().isEmpty()
        || reported.status() != RefundStatus.SUCCEEDED) {
      return Optional.empty();
    }
    ReportedRefund.Charged charged = reported.charged().get();
    Optional<Payment> payment = payments.findByExternalId(charged.paymentIntentId());
    if (payment.isEmpty()) {
      return Optional.empty();
    }
    if (!payment.get().isCounted()) {
      Refund refund =
          refunds.saveAndFlush(
              Refund.ofUncountedInStripe(payment.get(), charged.amount(), reported.externalId()));
      audit("REFUND_MADE_IN_STRIPE", AuditEvent.Outcome.SUCCESS, refund);
      return Optional.of(refund);
    }
    Optional<RefundableOrder> refundable = orders.refundable(payment.get().getOrderId());
    if (refundable.isEmpty()) {
      LOG.warn(
          "Provider refund {} is for payment {}, whose order can't be refunded here",
          reported.externalId(),
          payment.get().getId());
      return Optional.empty();
    }
    RefundableOrder order = refundable.get();
    boolean inFull = !order.total().isGreaterThan(order.refunded().plus(charged.amount()));
    Refund refund =
        Refund.madeInStripe(payment.get(), charged.amount(), inFull, reported.externalId());
    FeeReturn returned =
        fees.returnShare(
            charged.chargeId(),
            reported.externalId(),
            ReportedPayment.minorUnits(charged.amount()),
            ReportedPayment.minorUnits(payment.get().getAmount()));
    Currency currency = charged.amount().currency();
    refund.recordFeeReturn(
        new Money(
            BigDecimal.valueOf(returned.amountMinor(), currency.getDefaultFractionDigits()),
            currency),
        returned.refundId());
    refunds.saveAndFlush(refund);
    audit("REFUND_MADE_IN_STRIPE", AuditEvent.Outcome.SUCCESS, refund);
    return Optional.of(refund);
  }

  private Outcome succeed(Refund refund) {
    if (!refund.succeed()) {
      return Outcome.UNCHANGED;
    }
    if (refund.getKind() == RefundKind.DIFFERENCE) {
      // The order's total says so already, or the order never counted the payment (KAN-374).
      audit("PAYMENT_DIFFERENCE_RETURNED", AuditEvent.Outcome.SUCCESS, refund);
      return Outcome.SUCCEEDED;
    }
    // Settled money only: the order decides from its settled total, which excludes pending
    // refunds, so a pending refund that later fails cannot make this one look like full
    // repayment, and a quote that counted one is not trusted here (KAN-256).
    Money counted = refund.getAmount();
    if (refund.getSource() == RefundSource.STRIPE_DASHBOARD) {
      // Stripe lets the restaurant give back the whole charge, even when the order came to less
      // since. The order then counts no more than it had left, and staff are told of the rest.
      RefundableOrder order = orders.refundable(refund.getOrderId()).orElseThrow();
      Money left = order.total().minus(order.refunded());
      if (counted.isGreaterThan(left)) {
        paymentFlags.refundedTooMuch(
            refund.getPaymentId(),
            "%s %s went back in the Stripe Dashboard, but the order had only %s left."
                .formatted(
                    counted.amount().toPlainString(),
                    counted.currency().getCurrencyCode(),
                    left.amount().toPlainString()));
        audit("REFUND_ABOVE_ORDER", AuditEvent.Outcome.FAILURE, refund);
        counted = left;
      }
      if (counted.amount().signum() <= 0) {
        return Outcome.SUCCEEDED;
      }
    }
    boolean paidBackInFull = orders.recordRefund(refund.getOrderId(), counted, refund.getUnits());
    refund.recordPaidBackInFull(paidBackInFull);
    if (paidBackInFull) {
      coupons.release(refund.getOrderId());
    }
    audit("REFUND_SUCCEEDED", AuditEvent.Outcome.SUCCESS, refund);
    events.publishEvent(
        new RefundSucceeded(
            refund.getId(),
            refund.getOrderId(),
            refund.getLocationId(),
            counted,
            refund.isPaidBackInFull()));
    return Outcome.SUCCEEDED;
  }

  private Outcome fail(Refund refund, Optional<String> reason) {
    boolean wasSucceeded = refund.getStatus() == RefundStatus.SUCCEEDED;
    if (!refund.fail(reason)) {
      return Outcome.UNCHANGED;
    }
    paymentFlags.refundFailed(
        refund.getPaymentId(),
        "A refund of %s %s did not go through (reason: %.100s). %s Refund %s."
            .formatted(
                refund.getAmount().amount().toPlainString(),
                refund.getAmount().currency().getCurrencyCode(),
                refund.getFailureReason().orElseThrow(),
                nextStep(refund.getFailureReason().orElseThrow()),
                refund.getId()));
    if (wasSucceeded) {
      // The order already counts this money as given back; staff must sort it out with the
      // customer, so this is logged and audited rather than undone on the order.
      LOG.warn("Refund {} failed after it succeeded; the order still shows it", refund.getId());
      audit("REFUND_FAILED_AFTER_SUCCESS", AuditEvent.Outcome.FAILURE, refund);
    } else {
      audit("REFUND_FAILED", AuditEvent.Outcome.FAILURE, refund);
      if (refund.getKind() == RefundKind.DIFFERENCE) {
        keepDifference(refund);
      }
    }
    return Outcome.FAILED;
  }

  /**
   * The order holds the difference again that did not reach the guest's card, so staff see that it
   * still has to go back.
   */
  private void keepDifference(Refund refund) {
    refunds.saveAndFlush(refund);
    if (orders.lockForTill(refund.getOrderId()).filter(TillOrder::adjustable).isPresent()) {
      orders.recordTillCharge(
          refund.getOrderId(),
          refund.getAmount(),
          Money.zero(refund.getAmount().currency()),
          ledgers.read(refund.getOrderId()).ways());
    }
  }

  /**
   * What staff do about a failed refund. After a dispute or a refund made in Stripe the customer
   * has or may get their money already, so staff are never told to pay it a second time.
   */
  private static String nextStep(String reason) {
    return switch (reason) {
      case "charge_already_refunded" ->
          "Stripe says the money already went back, so check there before paying anything.";
      case "charge_disputed" ->
          """
          The customer disputed the payment, and their bank decides who gets the money, so don't \
          pay it back another way while the dispute is open.\
          """;
      default ->
          """
          The customer does not have the money. Refund it again or pay them back another way.\
          """;
    };
  }

  private void audit(String action, AuditEvent.Outcome outcome, Refund refund) {
    events.publishEvent(new AuditEvent(action, outcome, null, TARGET, refund.getId().toString()));
  }

  /** What the provider's word did. */
  public enum Outcome {
    /** No refund is stored for it and none could be recorded, such as one of another payment. */
    UNKNOWN,
    /** It repeated what was known, or the refund is still pending. */
    UNCHANGED,
    /** The money went back and the order records it. */
    SUCCEEDED,
    /** The provider could not give the money back. */
    FAILED,
    /** It names a stored refund but another payment, amount or provider refund. */
    MISMATCHED
  }
}

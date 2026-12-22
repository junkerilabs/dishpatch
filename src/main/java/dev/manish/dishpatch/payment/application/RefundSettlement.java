package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.RefundSucceeded;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.domain.ReportedRefund;
import dev.manish.dishpatch.payment.infrastructure.RefundRepository;
import dev.manish.dishpatch.pricing.RefundableOrder;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The one place the provider's word on a refund changes the refund and its order (KAN-118).
 * Stripe's answer to the send and its webhooks both come here, in any order and any number of
 * times: the refund only moves on from pending once, so the order records the money exactly once.
 * Whether the customer has everything back is decided here, from the cumulative settled total, not
 * at quote time when other refunds were still pending and might fail (KAN-256); only then is the
 * order marked refunded and its coupon use given back (BR-014).
 */
@Service
public class RefundSettlement {

  private static final Logger LOG = LoggerFactory.getLogger(RefundSettlement.class);
  private static final String TARGET = "refund";

  private final RefundRepository refunds;
  private final PayableOrders orders;
  private final CouponUsage coupons;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param refunds reads and saves refunds
   * @param orders records refunds on orders
   * @param coupons gives coupon uses back
   * @param events publishes audit and refund events
   */
  RefundSettlement(
      RefundRepository refunds,
      PayableOrders orders,
      CouponUsage coupons,
      ApplicationEventPublisher events) {
    this.refunds = refunds;
    this.orders = orders;
    this.coupons = coupons;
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
      LOG.info("No refund is stored for provider refund {}", reported.externalId());
      return Outcome.UNKNOWN;
    }
    Refund refund = stored.get();
    refund.recordProviderId(reported.externalId());
    Outcome outcome =
        switch (reported.status()) {
          case SUCCEEDED -> succeed(refund);
          case FAILED -> fail(refund, reported);
          case PENDING -> Outcome.UNCHANGED;
        };
    refunds.saveAndFlush(refund);
    return outcome;
  }

  private Outcome succeed(Refund refund) {
    if (!refund.succeed()) {
      return Outcome.UNCHANGED;
    }
    RefundableOrder order =
        orders
            .refundable(refund.getOrderId())
            .orElseThrow(
                () -> new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order."));
    // Settled money only: order.refunded() excludes pending refunds, so a pending refund that
    // later fails cannot make this one look like full repayment (KAN-256).
    boolean paidBackInFull = order.refunded().plus(refund.getAmount()).equals(order.total());
    refund.recordPaidBackInFull(paidBackInFull);
    orders.recordRefund(refund.getOrderId(), refund.getAmount(), refund.getUnits(), paidBackInFull);
    if (paidBackInFull) {
      coupons.release(refund.getOrderId());
    }
    audit("REFUND_SUCCEEDED", AuditEvent.Outcome.SUCCESS, refund);
    events.publishEvent(
        new RefundSucceeded(
            refund.getId(),
            refund.getOrderId(),
            refund.getLocationId(),
            refund.getAmount(),
            refund.isPaidBackInFull()));
    return Outcome.SUCCEEDED;
  }

  private Outcome fail(Refund refund, ReportedRefund reported) {
    boolean wasSucceeded = refund.getStatus() == RefundStatus.SUCCEEDED;
    if (!refund.fail(reported.failureReason())) {
      return Outcome.UNCHANGED;
    }
    if (wasSucceeded) {
      // The order already counts this money as given back; staff must sort it out with the
      // customer, so this is logged and audited rather than undone on the order.
      LOG.warn("Refund {} failed after it succeeded; the order still shows it", refund.getId());
      audit("REFUND_FAILED_AFTER_SUCCESS", AuditEvent.Outcome.FAILURE, refund);
    } else {
      audit("REFUND_FAILED", AuditEvent.Outcome.FAILURE, refund);
    }
    return Outcome.FAILED;
  }

  private void audit(String action, AuditEvent.Outcome outcome, Refund refund) {
    events.publishEvent(new AuditEvent(action, outcome, null, TARGET, refund.getId().toString()));
  }

  /** What the provider's word did. */
  public enum Outcome {
    /** No refund is stored for it, such as one made in Stripe's dashboard. */
    UNKNOWN,
    /** It repeated what was known, or the refund is still pending. */
    UNCHANGED,
    /** The money went back and the order records it. */
    SUCCEEDED,
    /** The provider could not give the money back. */
    FAILED
  }
}

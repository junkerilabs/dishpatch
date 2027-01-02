package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.loyalty.LoyaltyOrders;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.DisputeOpened;
import dev.manish.dishpatch.payment.domain.Dispute;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.ReportedDispute;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.infrastructure.DisputeRepository;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeApplicationFees;
import dev.manish.dishpatch.payment.infrastructure.StripeApplicationFees.FeeReturn;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps each disputed payment's dispute as Stripe reports it (KAN-223). A new dispute also flags
 * the payment for staff and, unless it is over already, tells the owners (KAN-234). When a dispute
 * closes as lost, Dishpatch returns its fee's share of what the bank gave back, and never more than
 * refunds left of it, so the restaurant never gets it twice. The points the order earned are taken
 * back too (KAN-331). A won dispute keeps the fee, a closed inquiry changes nothing, and a returned
 * fee is never taken back.
 */
@Service
public class Disputes {

  static final int MAX_DISPUTES = 20;
  private static final String TARGET = "dispute";
  private static final Logger LOG = LoggerFactory.getLogger(Disputes.class);

  private final DisputeRepository disputes;
  private final PaymentRepository payments;
  private final PaymentSettlement settlement;
  private final StripeApplicationFees fees;
  private final PayableOrders orders;
  private final LoyaltyOrders loyalty;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param disputes reads and saves disputes
   * @param payments finds the disputed payment
   * @param settlement flags a payment when its dispute opens
   * @param fees returns the Dishpatch fee
   * @param orders finds an order staff ask about
   * @param loyalty takes back what a charged-back order earned
   * @param events publishes audit events and new disputes
   * @param clock when reports were applied
   */
  @SuppressWarnings("checkstyle:ParameterNumber") // each collaborator is a separate concern
  Disputes(
      DisputeRepository disputes,
      PaymentRepository payments,
      PaymentSettlement settlement,
      StripeApplicationFees fees,
      PayableOrders orders,
      LoyaltyOrders loyalty,
      ApplicationEventPublisher events,
      Clock clock) {
    this.disputes = disputes;
    this.payments = payments;
    this.settlement = settlement;
    this.fees = fees;
    this.orders = orders;
    this.loyalty = loyalty;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Applies Stripe's report about a dispute. Reports may come late, twice or out of order; a closed
   * dispute stays closed, and the fee is returned at most once.
   *
   * @param reported what Stripe reports
   * @return false when no payment is stored for the disputed PaymentIntent
   */
  @Transactional
  public boolean report(ReportedDispute reported) {
    Optional<Payment> payment = payments.findByExternalId(reported.paymentIntentId());
    if (payment.isEmpty()) {
      LOG.warn(
          "Dispute {} names provider payment {}, which is not stored",
          reported.disputeId(),
          reported.paymentIntentId());
      return false;
    }
    Optional<Dispute> stored = disputes.findByExternalId(reported.disputeId());
    Dispute dispute;
    if (stored.isPresent()) {
      dispute = stored.get();
      if (dispute.report(reported, clock.instant())) {
        audit("DISPUTE_UPDATED", AuditEvent.Outcome.SUCCESS, dispute);
      }
    } else {
      dispute = Dispute.open(payment.get(), reported, clock.instant());
      settlement.dispute(reported.paymentIntentId(), dispute.getReason());
    }
    // Decided once, with the fee, so that a repeat counts nothing twice.
    final boolean lostNow = dispute.owesFee();
    if (lostNow) {
      returnFee(dispute, payment.get());
    }
    disputes.saveAndFlush(dispute);
    if (stored.isEmpty() && dispute.getOutcome().isEmpty()) {
      events.publishEvent(new DisputeOpened(dispute.getId()));
    }
    if (lostNow && payment.get().isCounted()) {
      takenByBank(dispute);
    }
    return true;
  }

  /**
   * The bank gave the customer their money back, so the order counts it as refunded, and the share
   * of its points goes back as for a refund (BR-015, KAN-331). The points and the coupon that the
   * customer used stay used: the restaurant did not agree to this one.
   */
  private void takenByBank(Dispute dispute) {
    orders
        .recordLostDispute(dispute.getOrderId(), dispute.getAmount())
        .ifPresent(order ->
            loyalty.refund(dispute.getOrderId(), dispute.getId(), order.refundedShare(), false));
  }

  private void returnFee(Dispute dispute, Payment payment) {
    FeeReturn returned =
        fees.returnDisputeShare(
            dispute.getChargeId(),
            dispute.getExternalId(),
            ReportedPayment.minorUnits(dispute.getAmount()),
            ReportedPayment.minorUnits(payment.getAmount()));
    BigDecimal amount =
        BigDecimal.valueOf(
            returned.amountMinor(), dispute.getAmount().currency().getDefaultFractionDigits());
    if (dispute.settleFee(
        new Money(amount, dispute.getAmount().currency()), returned.refundId(), clock.instant())) {
      audit("DISPUTE_FEE_RETURNED", AuditEvent.Outcome.SUCCESS, dispute);
    }
  }

  /**
   * An order's disputes, oldest first.
   *
   * @param orderId the order
   * @param staff who is asking
   * @return the disputes
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} when the order is not at
   *     one of the staff member's locations
   */
  @Transactional(readOnly = true)
  public List<DisputeView> list(UUID orderId, StaffMember staff) {
    if (orders.find(orderId).filter(order -> staff.worksAt(order.locationId())).isEmpty()) {
      throw new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order.");
    }
    return disputes.findByOrderIdOrderByCreatedAtAscIdAsc(orderId, Limit.of(MAX_DISPUTES)).stream()
        .map(DisputeView::of)
        .toList();
  }

  private void audit(String action, AuditEvent.Outcome outcome, Dispute dispute) {
    events.publishEvent(new AuditEvent(action, outcome, null, TARGET, dispute.getExternalId()));
  }
}

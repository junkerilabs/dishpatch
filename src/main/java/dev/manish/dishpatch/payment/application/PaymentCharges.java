package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeBalanceTransactions;
import dev.manish.dishpatch.payment.infrastructure.StripeEvents;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps what Stripe reports about a payment's charge (KAN-222, KAN-225): the charge's id, the
 * application fee Stripe took for Dishpatch, and what Stripe really charged in processing fees,
 * read from the charge's balance transaction, which can arrive after the payment succeeded. A
 * succeeded payment whose processing fee never arrives is flagged for staff after a set time.
 */
@Service
public class PaymentCharges {

  static final String FEE_NEVER_REPORTED =
      "Stripe has not reported the processing fee for this payment; check it in Stripe.";
  private static final String TARGET = "payment";
  private static final Logger LOG = LoggerFactory.getLogger(PaymentCharges.class);

  private final PaymentRepository payments;
  private final StripeBalanceTransactions balances;
  private final ProcessingFeeProperties properties;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param payments reads and saves payments
   * @param balances reads balance transactions
   * @param properties when a missing processing fee is flagged
   * @param events publishes audit events
   * @param clock dates flags
   */
  PaymentCharges(
      PaymentRepository payments,
      StripeBalanceTransactions balances,
      ProcessingFeeProperties properties,
      ApplicationEventPublisher events,
      Clock clock) {
    this.payments = payments;
    this.balances = balances;
    this.properties = properties;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Applies what Stripe reports about a charge. Reports may come late or twice; each value is kept
   * the first time it arrives.
   *
   * @param charge the report
   * @return false when no payment is stored for the charge's PaymentIntent
   */
  @Transactional
  public boolean report(StripeEvents.Data.ChargeUpdate charge) {
    Optional<Payment> stored = payments.findByExternalId(charge.paymentIntentId());
    if (stored.isEmpty()) {
      LOG.warn("A charge names provider payment {}, which is not stored", charge.paymentIntentId());
      return false;
    }
    Payment payment = stored.get();
    payment.recordCharge(charge.chargeId());
    charge.applicationFeeId().ifPresent(payment::recordApplicationFeeId);
    charge.cardOnReader().filter(card -> payment.isOnReader()).ifPresent(payment::recordCard);
    if (charge.balanceTransactionId().isPresent() && payment.getActualProcessingFee().isEmpty()) {
      String transactionId = charge.balanceTransactionId().get();
      long fee =
          balances.stripeFee(payment.getLocationId(), charge.paymentIntentId(), transactionId);
      Currency currency = payment.getAmount().currency();
      payment.recordProcessingFee(
          transactionId,
          new Money(BigDecimal.valueOf(fee, currency.getDefaultFractionDigits()), currency));
      audit("PAYMENT_PROCESSING_FEE_RECORDED", AuditEvent.Outcome.SUCCESS, payment);
    }
    payments.saveAndFlush(payment);
    return true;
  }

  /**
   * Notes the application fee Stripe took from a charge, as the platform account reports it.
   *
   * @param chargeId the charge
   * @param feeId Stripe's id for the application fee
   * @return false when no payment is stored for the charge yet; its charge events also carry the
   *     fee
   */
  @Transactional
  public boolean applicationFee(String chargeId, String feeId) {
    Optional<Payment> stored = payments.findByChargeId(chargeId);
    if (stored.isEmpty()) {
      LOG.info("Application fee {} names charge {}, which is not stored yet", feeId, chargeId);
      return false;
    }
    if (stored.get().recordApplicationFeeId(feeId)) {
      payments.saveAndFlush(stored.get());
    }
    return true;
  }

  /**
   * Flags succeeded payments of the current tenant whose processing fee Stripe has not reported
   * within the configured time.
   *
   * @return how many payments were flagged
   */
  @Transactional
  public int flagMissingProcessingFees() {
    Instant now = clock.instant();
    List<Payment> missing =
        payments.findMissingProcessingFees(
            PaymentStatus.SUCCEEDED,
            now.minus(properties.missingAfter()),
            Limit.of(properties.batchSize()));
    for (Payment payment : missing) {
      payment.flag(FEE_NEVER_REPORTED, now);
      payments.saveAndFlush(payment);
      audit("PAYMENT_FLAGGED", AuditEvent.Outcome.FAILURE, payment);
    }
    return missing.size();
  }

  private void audit(String action, AuditEvent.Outcome outcome, Payment payment) {
    events.publishEvent(new AuditEvent(action, outcome, null, TARGET, payment.getId().toString()));
  }
}

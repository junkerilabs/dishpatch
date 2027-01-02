package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.Intent;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ends the card payment of a cancelled order (KAN-253). Cancelling an online order schedules a task
 * in the same transaction, so a cancellation that commits is always followed up and one that rolls
 * back never is. The task, outside any transaction, cancels every PaymentIntent of the order that
 * is still open, so its client secret can no longer be confirmed, and then gives back a payment
 * that already arrived through the refund pipeline.
 *
 * <p>The task reads the order's payments only after the cancellation committed, so an intent a
 * checkout created while the order was being cancelled is found and cancelled too. A customer who
 * confirms just before the cancel reaches Stripe pays; that payment's webhook finds the order
 * cancelled and refunds it ({@link PaymentSettlement}), and the refund pipeline locks the payment,
 * so either path gives the money back once.
 */
@Service
public class CancelledOrderPayments {

  /** No order has anywhere near this many payment attempts. */
  static final int MAX_ATTEMPTS = 100;

  /** The flag on an attempt of a cancelled order that Stripe no longer has. */
  static final String MISSING_AT_STRIPE =
      """
      The order was cancelled, but Stripe no longer has this payment, so whether the customer \
      paid is unknown; check the restaurant's Stripe account.\
      """;

  private static final Logger LOG = LoggerFactory.getLogger(CancelledOrderPayments.class);

  private final PayableOrders orders;
  private final PaymentRepository payments;
  private final StripePaymentIntents stripe;
  private final PaymentSettlement settlement;
  private final RefundRequests refunds;
  private final ReaderPayments readers;
  private final ApplicationEventPublisher events;
  private final Clock clock;
  private final TransactionTemplate transactions;

  /**
   * Creates the service.
   *
   * @param orders reads orders
   * @param payments reads the order's payments
   * @param stripe reads and cancels intents
   * @param settlement records what Stripe says about each intent
   * @param refunds gives back a payment that arrived
   * @param readers ends a payment that a card reader still asks for
   * @param events publishes audit events
   * @param clock dates the flags it raises
   * @param transactionManager runs the refund and each flag in its own transaction
   */
  @SuppressWarnings("checkstyle:ParameterNumber") // each collaborator is a separate concern
  CancelledOrderPayments(
      PayableOrders orders,
      PaymentRepository payments,
      StripePaymentIntents stripe,
      PaymentSettlement settlement,
      RefundRequests refunds,
      ReaderPayments readers,
      ApplicationEventPublisher events,
      Clock clock,
      PlatformTransactionManager transactionManager) {
    this.orders = orders;
    this.payments = payments;
    this.stripe = stripe;
    this.settlement = settlement;
    this.refunds = refunds;
    this.readers = readers;
    this.events = events;
    this.clock = clock;
    this.transactions = new TransactionTemplate(transactionManager);
  }

  /**
   * Cancels the order's open intents and gives back a payment that arrived. Safe to run again: a
   * cancelled intent is skipped and a refund is asked for only while money is left.
   *
   * @param orderId the cancelled order
   * @return the refund asked for, or empty when none was needed
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@link
   *     dev.manish.dishpatch.payment.PaymentErrorCode#PAYMENT_PROVIDER_FAILED} when Stripe did not
   *     answer, so the task is tried again
   */
  public Optional<RefundView> settle(UUID orderId) {
    Optional<PayableOrder> order = orders.find(orderId);
    if (order.isEmpty() || !order.get().isCancelled()) {
      return Optional.empty();
    }
    for (Payment payment :
        payments.findByOrderIdOrderByAttemptAsc(orderId, Limit.of(MAX_ATTEMPTS))) {
      if (payment.getStatus().isTerminal()) {
        continue;
      }
      if (payment.isOnReader()) {
        readers.end(payment);
      } else {
        end(order.get(), payment);
      }
    }
    return transactions.execute(status -> refunds.refundCancelled(orderId));
  }

  /**
   * Ends one open intent. One that already succeeded or is still going through is recorded as
   * Stripe reports it: its webhook, or the success recorded here, refunds it.
   */
  private void end(PayableOrder order, Payment payment) {
    Optional<Intent> found = stripe.retrieve(order.locationId(), payment.getExternalId());
    if (found.isEmpty()) {
      LOG.warn(
          "Stripe has no payment {} of cancelled order {}; flagged for staff",
          payment.getExternalId(),
          order.id());
      flagMissing(payment.getId());
      return;
    }
    Intent intent = found.get();
    PaymentStatus status = intent.status();
    if (status.isTerminal() || status == PaymentStatus.PROCESSING) {
      settlement.settle(intent.payment());
      return;
    }
    settlement.settle(stripe.cancel(order.locationId(), payment.getExternalId()).payment());
  }

  /**
   * Flags an attempt the location's Stripe account no longer has, such as after the location moved
   * to another account, so staff see that whether the customer paid is unknown. A repeat changes
   * nothing.
   */
  private void flagMissing(UUID paymentId) {
    transactions.executeWithoutResult(status ->
        payments
            .findById(paymentId)
            .filter(payment -> payment.flag(MISSING_AT_STRIPE, clock.instant()))
            .ifPresent(payment -> {
              payments.saveAndFlush(payment);
              events.publishEvent(
                  new AuditEvent(
                      "PAYMENT_FLAGGED",
                      AuditEvent.Outcome.FAILURE,
                      null,
                      "payment",
                      payment.getId().toString()));
            }));
  }
}

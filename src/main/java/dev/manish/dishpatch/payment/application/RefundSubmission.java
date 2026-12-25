package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.domain.ReportedRefund;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.RefundRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeRefunds;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends a pending refund to Stripe in the worker (KAN-117). Stripe is called outside any database
 * transaction, with an idempotency key made from the refund's id, so a task that runs again after a
 * failure or a crash gets the same Stripe refund back instead of a second one. The refund keeps
 * Stripe's answer is settled at once through {@link RefundSettlement} (KAN-118); webhooks settle it
 * later if Stripe was still working on it. A refund Stripe refuses for good is failed at once, so
 * the money counts as left again and staff are told (KAN-334).
 */
@Service
public class RefundSubmission {

  private final RefundRepository refunds;
  private final PaymentRepository payments;
  private final StripeRefunds stripe;
  private final RefundSettlement settlement;
  private final TransactionTemplate transactions;

  /**
   * Creates the service.
   *
   * @param refunds reads and saves refunds
   * @param payments reads the refunded payment
   * @param stripe sends refunds
   * @param settlement applies Stripe's answer
   * @param transactionManager writes in short transactions
   */
  RefundSubmission(
      RefundRepository refunds,
      PaymentRepository payments,
      StripeRefunds stripe,
      RefundSettlement settlement,
      PlatformTransactionManager transactionManager) {
    this.refunds = refunds;
    this.payments = payments;
    this.stripe = stripe;
    this.settlement = settlement;
    this.transactions = new TransactionTemplate(transactionManager);
  }

  /**
   * Sends a refund of the current tenant, unless it was already sent or settled.
   *
   * @param refundId the refund
   */
  public void submit(UUID refundId) {
    Optional<Refund> pending =
        refunds
            .findById(refundId)
            .filter(refund -> refund.getStatus() == RefundStatus.PENDING)
            .filter(refund -> refund.getExternalId().isEmpty());
    if (pending.isEmpty()) {
      return;
    }
    Refund refund = pending.get();
    Payment payment = payments.findById(refund.getPaymentId()).orElseThrow();
    StripeRefunds.ProviderRefund sent;
    try {
      sent =
          stripe.create(
              TenantContext.require(),
              refund,
              payment.getExternalId(),
              payment.getApplicationFee().amount().signum() > 0);
    } catch (StripeRefunds.RefundRefusedException refused) {
      // Kept pending, the money would count as on its way back for ever (KAN-334).
      settlement.refused(refundId, refused.reason());
      return;
    }
    transactions.executeWithoutResult(status ->
        settlement.settle(
            new ReportedRefund(
                Optional.of(refundId),
                sent.id(),
                RefundStatus.fromStripe(sent.status()),
                Optional.ofNullable(sent.failureReason()))));
  }
}

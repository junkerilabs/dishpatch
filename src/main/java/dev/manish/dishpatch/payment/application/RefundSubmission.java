package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundStatus;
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
 * Stripe's id; its result is settled by KAN-118.
 */
@Service
public class RefundSubmission {

  private final RefundRepository refunds;
  private final PaymentRepository payments;
  private final StripeRefunds stripe;
  private final TransactionTemplate transactions;

  /**
   * Creates the service.
   *
   * @param refunds reads and saves refunds
   * @param payments reads the refunded payment
   * @param stripe sends refunds
   * @param transactionManager writes in short transactions
   */
  RefundSubmission(
      RefundRepository refunds,
      PaymentRepository payments,
      StripeRefunds stripe,
      PlatformTransactionManager transactionManager) {
    this.refunds = refunds;
    this.payments = payments;
    this.stripe = stripe;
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
    StripeRefunds.ProviderRefund sent =
        stripe.create(TenantContext.require(), refund, payment.getExternalId());
    transactions.executeWithoutResult(status -> {
      Refund current = refunds.findById(refundId).orElseThrow();
      current.recordProviderId(sent.id());
      refunds.saveAndFlush(current);
    });
  }
}

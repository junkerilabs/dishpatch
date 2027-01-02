package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.exception.StripeException;
import com.stripe.model.BalanceTransaction;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.infrastructure.StripeClients.StripeAccount;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Reads what Stripe really charged for a payment (KAN-225), from the charge's balance transaction
 * on the location's connected account.
 */
@Component
public class StripeBalanceTransactions {

  /** The fee detail type of Stripe's own processing fee. */
  static final String STRIPE_FEE = "stripe_fee";

  private static final Logger LOG = LoggerFactory.getLogger(StripeBalanceTransactions.class);

  private final StripeClients clients;

  /**
   * Creates the gateway.
   *
   * @param clients each location's connected account
   */
  public StripeBalanceTransactions(StripeClients clients) {
    this.clients = clients;
  }

  /**
   * Stripe's own processing fee on a balance transaction: the {@code stripe_fee} parts of its fee
   * details. The transaction's {@code fee} also holds Dishpatch's application fee, so it is not
   * used.
   *
   * @param locationId the location whose account holds the transaction
   * @param intentId the payment that it is for
   * @param transactionId the balance transaction, such as {@code txn_123}
   * @return the fee in the smallest currency unit
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED} when Stripe does
   *     not answer, so the caller tries again later
   */
  public long stripeFee(UUID locationId, String intentId, String transactionId) {
    StripeAccount account = clients.accountOf(locationId, intentId);
    try {
      BalanceTransaction transaction =
          account.client().v1().balanceTransactions().retrieve(transactionId, account.options());
      return stripeFee(transaction.getFeeDetails());
    } catch (StripeException e) {
      LOG.warn(
          "Stripe could not read balance transaction {} (request {}, code {})",
          transactionId,
          e.getRequestId(),
          e.getCode(),
          e);
      throw new DomainException(
          PaymentErrorCode.PAYMENT_PROVIDER_FAILED,
          "The payment provider did not answer. The fee will be read again later.");
    }
  }

  /**
   * The sum of the {@code stripe_fee} parts.
   *
   * @param details the transaction's fee details, or {@code null}
   * @return the sum in the smallest currency unit
   */
  static long stripeFee(List<BalanceTransaction.FeeDetail> details) {
    if (details == null) {
      return 0;
    }
    return details.stream()
        .filter(detail -> STRIPE_FEE.equals(detail.getType()))
        .mapToLong(detail -> detail.getAmount() == null ? 0 : detail.getAmount())
        .sum();
  }
}

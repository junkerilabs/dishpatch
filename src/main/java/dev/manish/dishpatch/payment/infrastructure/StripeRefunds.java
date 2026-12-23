package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.exception.StripeException;
import com.stripe.param.RefundCreateParams;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.PaymentVerification;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Sends refunds to Stripe through the location's own account (KAN-117). Each refund carries an
 * idempotency key made from its id, so a retried send never gives the money back twice.
 */
@Component
public class StripeRefunds {

  /** The refund's id in the Stripe refund's metadata, read back when settling it. */
  public static final String REFUND_ID = "refundId";

  private static final Logger LOG = LoggerFactory.getLogger(StripeRefunds.class);

  private final StripeClients clients;

  /**
   * Creates the gateway.
   *
   * @param clients each location's Stripe client
   */
  public StripeRefunds(StripeClients clients) {
    this.clients = clients;
  }

  /**
   * Sends a refund, or returns the one an earlier send of the same refund created.
   *
   * @param tenantId the restaurant
   * @param refund the pending refund
   * @param paymentIntentId the PaymentIntent the money goes back to
   * @param withApplicationFee whether the payment sent Dishpatch an application fee, which Stripe
   *     then gives back in proportion to the refund (KAN-226)
   * @return Stripe's answer
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public ProviderRefund create(
      UUID tenantId, Refund refund, String paymentIntentId, boolean withApplicationFee) {
    RefundCreateParams.Builder params =
        RefundCreateParams.builder()
            .setPaymentIntent(paymentIntentId)
            .setAmount(ReportedPayment.minorUnits(refund.getAmount()))
            .putMetadata(REFUND_ID, refund.getId().toString())
            .putMetadata(PaymentVerification.ORDER_ID, refund.getOrderId().toString())
            .putMetadata(PaymentVerification.TENANT_ID, tenantId.toString());
    if (withApplicationFee) {
      params.setRefundApplicationFee(true);
    }
    StripeClients.StripeAccount account = clients.account(refund.getLocationId());
    try {
      com.stripe.model.Refund created =
          account
              .client()
              .v1()
              .refunds()
              .create(params.build(), account.options(idempotencyKey(refund.getId())));
      return new ProviderRefund(created.getId(), created.getStatus(), created.getFailureReason());
    } catch (StripeException e) {
      LOG.warn(
          "Stripe could not refund {} (request {}, code {})",
          refund.getId(),
          e.getRequestId(),
          e.getCode(),
          e);
      throw new DomainException(
          PaymentErrorCode.PAYMENT_PROVIDER_FAILED,
          "The payment provider did not answer. The refund will be sent again.");
    }
  }

  /**
   * The idempotency key of one refund.
   *
   * @param refundId the refund
   * @return the key
   */
  static String idempotencyKey(UUID refundId) {
    return "refund-%s".formatted(refundId);
  }

  /**
   * A refund as Stripe reports it.
   *
   * @param id Stripe's id, such as {@code re_123}
   * @param status Stripe's status, such as {@code succeeded} or {@code pending}
   * @param failureReason why it failed, or {@code null}
   */
  public record ProviderRefund(String id, String status, String failureReason) {}
}

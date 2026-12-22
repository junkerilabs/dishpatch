package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.exception.StripeException;
import com.stripe.model.ApplicationFee;
import com.stripe.model.FeeRefund;
import com.stripe.net.RequestOptions;
import com.stripe.param.ApplicationFeeListParams;
import com.stripe.param.ApplicationFeeRefundCreateParams;
import com.stripe.param.ApplicationFeeRefundListParams;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Returns Dishpatch's application fee to a restaurant (KAN-223). Application fees live on the
 * platform's own account, so these calls send no {@code Stripe-Account} header and still work after
 * a restaurant disconnected its account. A return is found again by the dispute id in its metadata,
 * so a retry after a lost answer never returns the fee twice.
 */
@Component
public class StripeApplicationFees {

  /** The dispute's id in the fee refund's metadata. */
  static final String DISPUTE_ID_KEY = "disputeId";

  private static final long MAX_FEE_REFUNDS = 100;
  private static final Logger LOG = LoggerFactory.getLogger(StripeApplicationFees.class);

  private final StripePlatform platform;

  /**
   * Creates the gateway.
   *
   * @param platform the platform's client
   */
  public StripeApplicationFees(StripePlatform platform) {
    this.platform = platform;
  }

  /**
   * Returns what is left of the application fee on a charge after a lost dispute: the fee less what
   * refunds already returned. Nothing is sent when nothing is left or the charge had no fee.
   *
   * @param chargeId the disputed charge
   * @param disputeId the lost dispute, which names the return
   * @return what went back
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED} when Stripe does
   *     not answer, so the caller tries again later
   */
  public FeeReturn returnRemaining(String chargeId, String disputeId) {
    try {
      Optional<ApplicationFee> fee =
          platform
              .client()
              .v1()
              .applicationFees()
              .list(ApplicationFeeListParams.builder().setCharge(chargeId).setLimit(1L).build())
              .getData()
              .stream()
              .findFirst();
      if (fee.isEmpty()) {
        return FeeReturn.NONE;
      }
      Optional<FeeRefund> earlier = earlierReturn(fee.get().getId(), disputeId);
      if (earlier.isPresent()) {
        return new FeeReturn(earlier.get().getAmount(), Optional.of(earlier.get().getId()));
      }
      long left = remaining(fee.get().getAmount(), fee.get().getAmountRefunded());
      if (left == 0) {
        return FeeReturn.NONE;
      }
      FeeRefund refund =
          platform
              .client()
              .v1()
              .applicationFees()
              .refunds()
              .create(
                  fee.get().getId(),
                  ApplicationFeeRefundCreateParams.builder()
                      .setAmount(left)
                      .putMetadata(DISPUTE_ID_KEY, disputeId)
                      .build(),
                  RequestOptions.builder().setIdempotencyKey(idempotencyKey(disputeId)).build());
      return new FeeReturn(refund.getAmount(), Optional.of(refund.getId()));
    } catch (StripeException e) {
      LOG.warn(
          "Stripe could not return the fee for dispute {} (request {}, code {})",
          disputeId,
          e.getRequestId(),
          e.getCode(),
          e);
      throw new DomainException(
          PaymentErrorCode.PAYMENT_PROVIDER_FAILED,
          "The payment provider did not answer. The fee will be returned later.");
    }
  }

  private Optional<FeeRefund> earlierReturn(String feeId, String disputeId) throws StripeException {
    return platform
        .client()
        .v1()
        .applicationFees()
        .refunds()
        .list(feeId, ApplicationFeeRefundListParams.builder().setLimit(MAX_FEE_REFUNDS).build())
        .getData()
        .stream()
        .filter(refund ->
            refund.getMetadata() != null
                && disputeId.equals(refund.getMetadata().get(DISPUTE_ID_KEY)))
        .findFirst();
  }

  /**
   * What is left of a fee after earlier returns.
   *
   * @param fee the fee, in the smallest currency unit
   * @param alreadyReturned what refunds already returned, or {@code null} for none
   * @return what is left; never below zero
   */
  static long remaining(Long fee, Long alreadyReturned) {
    long total = fee == null ? 0 : fee;
    long returned = alreadyReturned == null ? 0 : alreadyReturned;
    return Math.max(0, total - returned);
  }

  /**
   * The idempotency key of one dispute's fee return.
   *
   * @param disputeId the dispute
   * @return the key
   */
  static String idempotencyKey(String disputeId) {
    return "dispute-fee-%s".formatted(disputeId);
  }

  /**
   * What went back to the restaurant.
   *
   * @param amountMinor the returned amount in the smallest currency unit
   * @param refundId Stripe's id for the fee refund, empty when nothing went back
   */
  public record FeeReturn(long amountMinor, Optional<String> refundId) {

    /** Nothing was left to return. */
    public static final FeeReturn NONE = new FeeReturn(0, Optional.empty());
  }
}

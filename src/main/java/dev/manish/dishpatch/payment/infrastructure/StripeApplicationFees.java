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
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;
import java.util.function.ToLongFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Returns Dishpatch's application fee to a restaurant after a lost dispute (KAN-223) or a refund
 * made in its Stripe Dashboard (KAN-224). Application fees live on the platform's own account, so
 * these calls send no {@code Stripe-Account} header and still work after a restaurant disconnected
 * its account. A return is found again by the dispute's or refund's id in its metadata, so a retry
 * after a lost answer never returns the fee twice.
 */
@Component
public class StripeApplicationFees {

  /** The dispute's id in the fee refund's metadata. */
  static final String DISPUTE_ID_KEY = "disputeId";

  /** Stripe's id for a Dashboard refund in the fee refund's metadata (KAN-224). */
  static final String STRIPE_REFUND_ID_KEY = "stripeRefundId";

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
   * Returns the fee's share of a lost dispute: of all that the charge took when the bank gave all
   * of it back, and in proportion when it gave back a part. Never more than is not returned yet.
   *
   * @param chargeId the disputed charge
   * @param disputeId Stripe's id for the dispute, which names the return
   * @param lostMinor what the bank gave back, in the smallest currency unit
   * @param chargedMinor what the charge took, in the smallest currency unit
   * @return what went back
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED} when Stripe does
   *     not answer, so the caller tries again later
   */
  public FeeReturn returnDisputeShare(
      String chargeId, String disputeId, long lostMinor, long chargedMinor) {
    return returnFee(
        chargeId,
        DISPUTE_ID_KEY,
        disputeId,
        "dispute-fee-%s".formatted(disputeId),
        fee ->
            Math.min(
                share(fee.getAmount(), lostMinor, chargedMinor),
                remaining(fee.getAmount(), fee.getAmountRefunded())));
  }

  /**
   * Returns the fee's share of a refund someone made in the restaurant's Stripe Dashboard
   * (KAN-224), where Stripe does not return the application fee: the fee times the refunded part of
   * the charge, rounded to the nearest unit and capped at what is not returned yet.
   *
   * @param chargeId the refunded charge
   * @param refundId Stripe's id for the refund, which names the return
   * @param refundedMinor what the refund gave back, in the smallest currency unit
   * @param chargedMinor what the charge took, in the smallest currency unit
   * @return what went back
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED} when Stripe does
   *     not answer, so the caller tries again later
   */
  public FeeReturn returnShare(
      String chargeId, String refundId, long refundedMinor, long chargedMinor) {
    return returnFee(
        chargeId,
        STRIPE_REFUND_ID_KEY,
        refundId,
        "refund-fee-%s".formatted(refundId),
        fee ->
            Math.min(
                share(fee.getAmount(), refundedMinor, chargedMinor),
                remaining(fee.getAmount(), fee.getAmountRefunded())));
  }

  private FeeReturn returnFee(
      String chargeId,
      String metadataKey,
      String metadataValue,
      String idempotencyKey,
      ToLongFunction<ApplicationFee> toReturn) {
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
      Optional<FeeRefund> earlier = earlierReturn(fee.get().getId(), metadataKey, metadataValue);
      if (earlier.isPresent()) {
        return new FeeReturn(earlier.get().getAmount(), Optional.of(earlier.get().getId()));
      }
      long amount = toReturn.applyAsLong(fee.get());
      if (amount == 0) {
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
                      .setAmount(amount)
                      .putMetadata(metadataKey, metadataValue)
                      .build(),
                  RequestOptions.builder().setIdempotencyKey(idempotencyKey).build());
      return new FeeReturn(refund.getAmount(), Optional.of(refund.getId()));
    } catch (StripeException e) {
      LOG.warn(
          "Stripe could not return the fee for {} {} (request {}, code {})",
          metadataKey,
          metadataValue,
          e.getRequestId(),
          e.getCode(),
          e);
      throw new DomainException(
          PaymentErrorCode.PAYMENT_PROVIDER_FAILED,
          "The payment provider did not answer. The fee will be returned later.");
    }
  }

  private Optional<FeeRefund> earlierReturn(String feeId, String key, String value)
      throws StripeException {
    return platform
        .client()
        .v1()
        .applicationFees()
        .refunds()
        .list(feeId, ApplicationFeeRefundListParams.builder().setLimit(MAX_FEE_REFUNDS).build())
        .getData()
        .stream()
        .filter(
            refund -> refund.getMetadata() != null && value.equals(refund.getMetadata().get(key)))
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
   * The fee's share of a refund, rounded to the nearest unit, half up.
   *
   * @param fee the fee, in the smallest currency unit
   * @param refunded what the refund gave back
   * @param charged what the charge took
   * @return the share; zero when nothing was charged
   */
  static long share(Long fee, long refunded, long charged) {
    if (fee == null || charged <= 0 || refunded <= 0) {
      return 0;
    }
    return BigDecimal.valueOf(fee)
        .multiply(BigDecimal.valueOf(Math.min(refunded, charged)))
        .divide(BigDecimal.valueOf(charged), 0, RoundingMode.HALF_UP)
        .longValueExact();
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

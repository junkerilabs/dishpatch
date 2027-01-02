package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.StripeException;
import com.stripe.param.RefundCreateParams;
import com.stripe.param.RefundListParams;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.PaymentVerification;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Sends refunds to Stripe through the location's own account (KAN-117). Each refund carries an
 * idempotency key made from its id, so a retried send never gives the money back twice.
 *
 * <p>Stripe forgets a key once it is 24 hours old. A refund older than that, such as one whose kept
 * task is run again by hand, is first looked for among the payment's refunds at Stripe (KAN-278).
 */
@Component
public class StripeRefunds {

  /** The refund's id in the Stripe refund's metadata, read back when settling it. */
  public static final String REFUND_ID = "refundId";

  /** How long Stripe is trusted to know a key: its 24 hours, less an hour for clocks and delays. */
  static final Duration KEY_LIFETIME = Duration.ofHours(23);

  /** Stripe's largest page; one payment never has as many refunds. */
  private static final long MAX_REFUNDS = 100L;

  /**
   * The codes of requests Stripe turns down for now and may take later, once the account has the
   * money or its owner confirmed the request (docs.stripe.com/error-codes). Every other invalid
   * request stays invalid however often it is sent.
   */
  private static final Set<String> RETRYABLE =
      Set.of(
          "action_blocked",
          "anomalous_money_movement_request",
          "balance_insufficient",
          "inactive_api_operation_confirmation_required");

  private static final Logger LOG = LoggerFactory.getLogger(StripeRefunds.class);

  private final StripeClients clients;
  private final Clock clock;

  /**
   * Creates the gateway.
   *
   * @param clients each location's Stripe client
   * @param clock tells whether Stripe may have forgotten a refund's key
   */
  public StripeRefunds(StripeClients clients, Clock clock) {
    this.clients = clients;
    this.clock = clock;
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
   * @throws RefundRefusedException when Stripe refuses it and would refuse it again, such as for a
   *     disputed payment (KAN-334)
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
    return send(
        new Ask(refund.getId(), refund.getLocationId(), refund.getCreatedAt()),
        paymentIntentId,
        params.build());
  }

  /**
   * Gives back what is left on a gift card that a guest bought on the website (KAN-500), or returns
   * the refund that an earlier send made.
   *
   * @param ask which refund, whose account and when it was asked for
   * @param paymentIntentId the PaymentIntent the money goes back to
   * @param amount how much
   * @return Stripe's answer
   * @throws DomainException with the codes of {@link #create}
   * @throws RefundRefusedException when Stripe refuses it and would refuse it again
   */
  public ProviderRefund createForGiftCard(Ask ask, String paymentIntentId, Money amount) {
    return send(
        ask,
        paymentIntentId,
        RefundCreateParams.builder()
            .setPaymentIntent(paymentIntentId)
            .setAmount(ReportedPayment.minorUnits(amount))
            .putMetadata(REFUND_ID, ask.id().toString())
            .build());
  }

  private ProviderRefund send(Ask ask, String paymentIntentId, RefundCreateParams params) {
    StripeClients.StripeAccount account = clients.accountOf(ask.locationId(), paymentIntentId);
    try {
      if (ask.askedAt().plus(KEY_LIFETIME).isBefore(clock.instant())) {
        Optional<com.stripe.model.Refund> earlier = sentEarlier(account, ask.id(), paymentIntentId);
        if (earlier.isPresent()) {
          LOG.info("Refund {} had already reached Stripe; not sent again", ask.id());
          return provider(earlier.get());
        }
      }
      com.stripe.model.Refund created =
          account.client().v1().refunds().create(params, account.options(idempotencyKey(ask.id())));
      return provider(created);
    } catch (InvalidRequestException e) {
      if (!RETRYABLE.contains(Objects.toString(e.getCode(), ""))) {
        LOG.warn(
            "Stripe refused refund {} for good (request {}, code {})",
            ask.id(),
            e.getRequestId(),
            e.getCode(),
            e);
        throw new RefundRefusedException(e);
      }
      throw notAnswered(ask.id(), e);
    } catch (StripeException e) {
      throw notAnswered(ask.id(), e);
    }
  }

  private static DomainException notAnswered(UUID refundId, StripeException e) {
    LOG.warn(
        "Stripe could not refund {} (request {}, code {})",
        refundId,
        e.getRequestId(),
        e.getCode(),
        e);
    return new DomainException(
        PaymentErrorCode.PAYMENT_PROVIDER_FAILED,
        "The payment provider did not answer. The refund will be sent again.");
  }

  /** The payment's refund at Stripe that carries this refund's id, when an earlier send made it. */
  private static Optional<com.stripe.model.Refund> sentEarlier(
      StripeClients.StripeAccount account, UUID refundId, String paymentIntentId)
      throws StripeException {
    String id = refundId.toString();
    return account
        .client()
        .v1()
        .refunds()
        .list(
            RefundListParams.builder()
                .setPaymentIntent(paymentIntentId)
                .setLimit(MAX_REFUNDS)
                .build(),
            account.options())
        .getData()
        .stream()
        .filter(sent -> sent.getMetadata() != null && id.equals(sent.getMetadata().get(REFUND_ID)))
        .findFirst();
  }

  private static ProviderRefund provider(com.stripe.model.Refund refund) {
    return new ProviderRefund(refund.getId(), refund.getStatus(), refund.getFailureReason());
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
   * Which refund is sent.
   *
   * @param id its id, the same for every retry
   * @param locationId the location whose account gives it back
   * @param askedAt when it was asked for
   */
  public record Ask(UUID id, UUID locationId, Instant askedAt) {}

  /** Stripe refused a refund and would refuse it again, so it is not sent again (KAN-334). */
  public static final class RefundRefusedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String reason;

    /**
     * Creates the exception.
     *
     * @param refusal Stripe's answer
     */
    public RefundRefusedException(InvalidRequestException refusal) {
      super("Stripe refused the refund", refusal);
      this.reason = Objects.toString(refusal.getCode(), "invalid_request");
    }

    /**
     * Why, as Stripe's code.
     *
     * @return the code, such as {@code charge_disputed}
     */
    public String reason() {
      return reason;
    }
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

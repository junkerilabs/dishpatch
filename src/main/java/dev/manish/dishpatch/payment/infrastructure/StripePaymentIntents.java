package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.param.PaymentIntentCancelParams;
import com.stripe.param.PaymentIntentCreateParams;
import com.stripe.param.PaymentIntentRetrieveParams;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.PaymentVerification;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.infrastructure.StripeClients.StripeAccount;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Currency;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Creates and reads Stripe PaymentIntents on each location's connected account (KAN-111, KAN-215),
 * with the SDK's idempotency keys so a retried create never makes a second intent. An intent the
 * account no longer has reads as empty rather than as a provider failure, so callers can end that
 * attempt.
 */
@Component
public class StripePaymentIntents {

  private static final Logger LOG = LoggerFactory.getLogger(StripePaymentIntents.class);

  /** Stripe's error code for an object its account does not have. */
  private static final String RESOURCE_MISSING = "resource_missing";

  private final StripeClients clients;

  /**
   * Creates the gateway.
   *
   * @param clients each location's Stripe client
   */
  public StripePaymentIntents(StripeClients clients) {
    this.clients = clients;
  }

  /**
   * Creates a PaymentIntent, or returns the one an earlier call with the same key created.
   *
   * @param intent what to collect and for which order
   * @param idempotencyKey the same for every retry of one attempt
   * @return the intent
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public Intent create(NewIntent intent, String idempotencyKey) {
    PaymentIntentCreateParams.Builder params =
        PaymentIntentCreateParams.builder()
            .setAmount(ReportedPayment.minorUnits(intent.amount()))
            .setCurrency(intent.amount().currency().getCurrencyCode().toLowerCase(Locale.ROOT))
            .setAutomaticPaymentMethods(
                PaymentIntentCreateParams.AutomaticPaymentMethods.builder()
                    .setEnabled(true)
                    .build())
            .setDescription("Order %s".formatted(intent.orderNumber()))
            .putMetadata(PaymentVerification.TENANT_ID, intent.tenantId().toString())
            .putMetadata(PaymentVerification.ORDER_ID, intent.orderId().toString())
            .putMetadata(PaymentVerification.LOCATION_ID, intent.locationId().toString());
    if (intent.applicationFee().amount().signum() > 0) {
      params.setApplicationFeeAmount(ReportedPayment.minorUnits(intent.applicationFee()));
    }
    StripeAccount account = clients.chargingAccount(intent.locationId());
    try {
      return view(
          account
              .client()
              .v1()
              .paymentIntents()
              .create(params.build(), account.options(idempotencyKey)));
    } catch (StripeException e) {
      throw failed("create a payment for order %s".formatted(intent.orderId()), e);
    }
  }

  /**
   * Reads a PaymentIntent's latest state.
   *
   * @param locationId the location whose account owns it
   * @param intentId the intent
   * @return the intent, or empty when the location's Stripe account no longer has it, such as after
   *     the location moved to another account or from test to live keys
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public Optional<Intent> retrieve(UUID locationId, String intentId) {
    try {
      return Optional.of(view(fetch(clients.account(locationId), intentId)));
    } catch (InvalidRequestException e) {
      if (RESOURCE_MISSING.equals(e.getCode())) {
        LOG.warn("Stripe has no payment {} (request {})", intentId, e.getRequestId());
        return Optional.empty();
      }
      throw failed("read payment %s".formatted(intentId), e);
    } catch (StripeException e) {
      throw failed("read payment %s".formatted(intentId), e);
    }
  }

  /**
   * Cancels a PaymentIntent nobody paid, so a late payment cannot arrive for a cancelled order
   * (KAN-108). Stripe refuses to cancel one that succeeded or is processing.
   *
   * @param locationId the location whose account owns it
   * @param intentId the intent
   * @return the intent after the cancel
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public Intent cancel(UUID locationId, String intentId) {
    try {
      StripeAccount account = clients.account(locationId);
      return view(
          account
              .client()
              .v1()
              .paymentIntents()
              .cancel(intentId, PaymentIntentCancelParams.builder().build(), account.options()));
    } catch (StripeException e) {
      throw failed("cancel payment %s".formatted(intentId), e);
    }
  }

  /**
   * The key a location's checkout page uses with Stripe.js.
   *
   * @param locationId the location
   * @return the publishable key, or empty when none is saved
   */
  public String publishableKey(UUID locationId) {
    return clients.account(locationId).publishableKey();
  }

  /**
   * The connected account a location's checkout page starts Stripe.js for.
   *
   * @param locationId the location
   * @return Stripe's id for the account, such as {@code acct_123}
   */
  public String accountId(UUID locationId) {
    return clients.account(locationId).accountId();
  }

  private static PaymentIntent fetch(StripeAccount account, String intentId)
      throws StripeException {
    return account
        .client()
        .v1()
        .paymentIntents()
        .retrieve(intentId, PaymentIntentRetrieveParams.builder().build(), account.options());
  }

  private static Intent view(PaymentIntent intent) {
    return new Intent(reported(intent), intent.getClientSecret());
  }

  /**
   * A PaymentIntent as a provider report, from an API answer or a webhook's event.
   *
   * @param intent the intent
   * @return the report
   */
  public static ReportedPayment reported(PaymentIntent intent) {
    return new ReportedPayment(
        intent.getId(),
        PaymentStatus.fromStripe(intent.getStatus()),
        intent.getAmount(),
        Currency.getInstance(intent.getCurrency().toUpperCase(Locale.ROOT)),
        intent.getMetadata() == null ? Map.of() : intent.getMetadata());
  }

  private static DomainException failed(String what, StripeException e) {
    LOG.warn("Stripe could not {} (request {}, code {})", what, e.getRequestId(), e.getCode(), e);
    return new DomainException(
        PaymentErrorCode.PAYMENT_PROVIDER_FAILED,
        "The payment provider did not answer. Please try again in a moment.");
  }

  /**
   * What a new PaymentIntent collects.
   *
   * @param tenantId the restaurant
   * @param orderId the order
   * @param locationId the order's location, whose account collects it
   * @param orderNumber the number the customer sees on their statement description
   * @param amount the order's stored total
   * @param applicationFee the order's snapshot Dishpatch fee, sent as {@code
   *     application_fee_amount} (KAN-222); zero sends none
   */
  public record NewIntent(
      UUID tenantId,
      UUID orderId,
      UUID locationId,
      String orderNumber,
      Money amount,
      Money applicationFee) {}

  /**
   * A PaymentIntent as this application needs it.
   *
   * @param payment what Stripe reports about it
   * @param clientSecret the secret the customer's browser confirms it with
   */
  public record Intent(ReportedPayment payment, String clientSecret) {

    /**
     * The intent id.
     *
     * @return such as {@code pi_123}
     */
    public String id() {
      return payment.externalId();
    }

    /**
     * Its status.
     *
     * @return the status
     */
    public PaymentStatus status() {
      return payment.status();
    }

    /** Leaves the client secret out of logs. */
    @Override
    public String toString() {
      return "Intent[id=%s, status=%s]".formatted(id(), status());
    }
  }
}

package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentCreateParams;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Creates and reads Stripe PaymentIntents through each location's own account (KAN-111), with the
 * SDK's idempotency keys so a retried create never makes a second intent.
 */
@Component
public class StripePaymentIntents {

  /** Metadata names, read back by the webhook handlers to find the order. */
  public static final String TENANT_ID = "tenantId";

  /** The order's id in the intent's metadata. */
  public static final String ORDER_ID = "orderId";

  /** The location's id in the intent's metadata. */
  public static final String LOCATION_ID = "locationId";

  private static final Logger LOG = LoggerFactory.getLogger(StripePaymentIntents.class);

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
    PaymentIntentCreateParams params =
        PaymentIntentCreateParams.builder()
            .setAmount(minorUnits(intent.amount()))
            .setCurrency(intent.amount().currency().getCurrencyCode().toLowerCase(Locale.ROOT))
            .setAutomaticPaymentMethods(
                PaymentIntentCreateParams.AutomaticPaymentMethods.builder()
                    .setEnabled(true)
                    .build())
            .setDescription("Order %s".formatted(intent.orderNumber()))
            .putMetadata(TENANT_ID, intent.tenantId().toString())
            .putMetadata(ORDER_ID, intent.orderId().toString())
            .putMetadata(LOCATION_ID, intent.locationId().toString())
            .build();
    RequestOptions options = RequestOptions.builder().setIdempotencyKey(idempotencyKey).build();
    try {
      return view(
          clients
              .account(intent.locationId())
              .client()
              .v1()
              .paymentIntents()
              .create(params, options));
    } catch (StripeException e) {
      throw failed("create a payment for order %s".formatted(intent.orderId()), e);
    }
  }

  /**
   * Reads a PaymentIntent's latest state.
   *
   * @param locationId the location whose account owns it
   * @param intentId the intent
   * @return the intent
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public Intent retrieve(UUID locationId, String intentId) {
    try {
      return view(clients.account(locationId).client().v1().paymentIntents().retrieve(intentId));
    } catch (StripeException e) {
      throw failed("read payment %s".formatted(intentId), e);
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
   * Stripe counts in the currency's smallest unit, such as cents.
   *
   * @param amount the amount
   * @return the amount in minor units
   */
  static long minorUnits(Money amount) {
    return amount
        .amount()
        .movePointRight(amount.currency().getDefaultFractionDigits())
        .longValueExact();
  }

  private static Intent view(PaymentIntent intent) {
    return new Intent(
        intent.getId(), PaymentStatus.fromStripe(intent.getStatus()), intent.getClientSecret());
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
   */
  public record NewIntent(
      UUID tenantId, UUID orderId, UUID locationId, String orderNumber, Money amount) {}

  /**
   * A PaymentIntent as this application needs it.
   *
   * @param id the intent id
   * @param status its status
   * @param clientSecret the secret the customer's browser confirms it with
   */
  public record Intent(String id, PaymentStatus status, String clientSecret) {

    /** Leaves the client secret out of logs. */
    @Override
    public String toString() {
      return "Intent[id=%s, status=%s]".formatted(id, status);
    }
  }
}

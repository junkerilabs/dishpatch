package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.exception.CardException;
import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.StripeException;
import com.stripe.model.ConfirmationToken;
import com.stripe.model.PaymentIntent;
import com.stripe.param.ConfirmationTokenRetrieveParams;
import com.stripe.param.PaymentIntentCancelParams;
import com.stripe.param.PaymentIntentConfirmParams;
import com.stripe.param.PaymentIntentCreateParams;
import com.stripe.param.PaymentIntentRetrieveParams;
import com.stripe.param.PaymentIntentUpdateParams;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.GiftCardPurchase;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.PaymentVerification;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.infrastructure.StripeClients.StripeAccount;
import dev.manish.dishpatch.pricing.CardFunding;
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

  /** Stripe's error code for a charge below its smallest amount for the currency. */
  private static final String AMOUNT_TOO_SMALL = "amount_too_small";

  /** The request parameter Stripe names when it refuses a confirmation token. */
  private static final String TOKEN_PARAM = "confirmation_token";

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
    PaymentIntentCreateParams.Builder params = collecting(intent);
    if (intent.serverConfirmsOnly()) {
      // Stripe then refuses a confirmation made with the browser's publishable key and client
      // secret, so no card is charged before the server priced it (KAN-330). Only cards, their
      // wallets included, can be surcharged, and Stripe documents this mode for cards.
      params
          .setConfirmationMethod(PaymentIntentCreateParams.ConfirmationMethod.MANUAL)
          .addAllowedPaymentMethodType(PaymentIntentCreateParams.AllowedPaymentMethodType.CARD);
    } else {
      params.setAutomaticPaymentMethods(
          PaymentIntentCreateParams.AutomaticPaymentMethods.builder().setEnabled(true).build());
    }
    return send(intent, params, idempotencyKey);
  }

  /**
   * Creates a PaymentIntent for a card that the guest holds to a reader (KAN-374), or returns the
   * one an earlier call with the same key created. Only a reader of the location's account can
   * charge it, and the money is taken as soon as the card is approved.
   *
   * @param intent what to collect and for which order
   * @param idempotencyKey the same for every retry of one payment
   * @return the intent
   * @throws DomainException with the codes of {@link #create}
   */
  public Intent createForReader(NewIntent intent, String idempotencyKey) {
    return send(
        intent,
        collecting(intent)
            .addAllowedPaymentMethodType(
                PaymentIntentCreateParams.AllowedPaymentMethodType.CARD_PRESENT),
        idempotencyKey);
  }

  private static PaymentIntentCreateParams.Builder collecting(NewIntent intent) {
    PaymentIntentCreateParams.Builder params =
        PaymentIntentCreateParams.builder()
            .setAmount(ReportedPayment.minorUnits(intent.amount()))
            .setCurrency(intent.amount().currency().getCurrencyCode().toLowerCase(Locale.ROOT))
            .setDescription("Order %s".formatted(intent.orderNumber()))
            .putMetadata(PaymentVerification.TENANT_ID, intent.tenantId().toString())
            .putMetadata(PaymentVerification.ORDER_ID, intent.orderId().toString())
            .putMetadata(PaymentVerification.LOCATION_ID, intent.locationId().toString());
    if (intent.applicationFee().amount().signum() > 0) {
      params.setApplicationFeeAmount(ReportedPayment.minorUnits(intent.applicationFee()));
    }
    return params;
  }

  private Intent send(
      NewIntent intent, PaymentIntentCreateParams.Builder params, String idempotencyKey) {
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
   * Creates the payment for a gift card that a guest buys on the website (KAN-500), or returns the
   * one an earlier call for the same purchase created. All of it is the restaurant's.
   *
   * @param tenantId the restaurant
   * @param purchase the purchase
   * @return the intent
   * @throws DomainException with {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public Intent createForGiftCard(UUID tenantId, GiftCardPurchase purchase) {
    String id = purchase.getId().toString();
    PaymentIntentCreateParams params =
        PaymentIntentCreateParams.builder()
            .setAmount(ReportedPayment.minorUnits(purchase.getAmount()))
            .setCurrency(purchase.getAmount().currency().getCurrencyCode().toLowerCase(Locale.ROOT))
            .setDescription("Gift card")
            .putMetadata(PaymentVerification.TENANT_ID, tenantId.toString())
            .putMetadata(PaymentVerification.GIFT_CARD_PURCHASE_ID, id)
            .putMetadata(PaymentVerification.LOCATION_ID, purchase.getLocationId().toString())
            // Cards and their wallets only: the gift card is spent at once, and a bank payment may
            // still fail days later.
            .addAllowedPaymentMethodType(PaymentIntentCreateParams.AllowedPaymentMethodType.CARD)
            .build();
    StripeAccount account = clients.chargingAccount(purchase.getLocationId());
    try {
      return view(
          account
              .client()
              .v1()
              .paymentIntents()
              .create(params, account.options("gift-card-%s-payment".formatted(id))));
    } catch (StripeException e) {
      throw failed("create a payment for gift card purchase %s".formatted(id), e);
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
    return read(locationId, intentId, PaymentIntentRetrieveParams.builder().build());
  }

  /**
   * Reads the latest state of a payment on a card reader, with the card that paid it (KAN-374).
   *
   * @param locationId the location whose account owns it
   * @param intentId the intent
   * @return as {@link #retrieve(UUID, String)}
   * @throws DomainException as {@link #retrieve(UUID, String)}
   */
  public Optional<Intent> retrieveWithCard(UUID locationId, String intentId) {
    return read(
        locationId,
        intentId,
        PaymentIntentRetrieveParams.builder().addExpand("latest_charge").build());
  }

  /**
   * The card that paid an intent, online or on a reader, to tell the guest where their money goes
   * back to.
   *
   * @param locationId the location whose account owns it
   * @param intentId the intent
   * @return its brand and last four digits, such as {@code Visa ending in 4242}; empty for another
   *     way to pay, and when the location's Stripe account no longer has the intent
   * @throws DomainException as {@link #retrieve(UUID, String)}
   */
  public Optional<String> cardOf(UUID locationId, String intentId) {
    return find(
            locationId,
            intentId,
            PaymentIntentRetrieveParams.builder().addExpand("latest_charge").build())
        .flatMap(intent -> StripeCards.named(intent.getLatestChargeObject()));
  }

  private Optional<Intent> read(
      UUID locationId, String intentId, PaymentIntentRetrieveParams params) {
    return find(locationId, intentId, params).map(StripePaymentIntents::view);
  }

  private Optional<PaymentIntent> find(
      UUID locationId, String intentId, PaymentIntentRetrieveParams params) {
    try {
      return Optional.of(fetch(clients.accountOf(locationId, intentId), intentId, params));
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
   * How the card behind a confirmation token is funded (KAN-238), and whether it is a saved card or
   * one to save (KAN-113). The checkout page makes the token with Stripe.js from what the customer
   * entered, a wallet included, and Stripe reports the card's funding on it before anything is
   * charged.
   *
   * @param locationId the location whose account the token was made for
   * @param confirmationToken the token, such as {@code ctoken_123}
   * @return the card, its funding {@link CardFunding#UNKNOWN} for a token that is not a card or
   *     whose funding Stripe does not know
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_CARD_REFUSED} for a token Stripe
   *     does not have or that expired, {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public EnteredCard card(UUID locationId, String confirmationToken) {
    ConfirmationToken token = token(locationId, confirmationToken);
    ConfirmationToken.PaymentMethodPreview preview = token.getPaymentMethodPreview();
    CardFunding funding =
        preview == null || preview.getCard() == null
            ? CardFunding.UNKNOWN
            : CardFunding.fromStripe(preview.getCard().getFunding());
    boolean kept =
        token.getSetupFutureUsage() != null || (preview != null && preview.getCustomer() != null);
    return new EnteredCard(funding, kept);
  }

  /**
   * Whether an intent was last confirmed with this token rather than waiting for a card entered
   * since (KAN-330). Stripe notes the intent on a token once it is used.
   *
   * @param locationId the location whose account the token was made for
   * @param intentId the intent
   * @param confirmationToken the token
   * @return true when the token already confirmed the intent
   * @throws DomainException with the codes of {@link #card}
   */
  public boolean confirmedWith(UUID locationId, String intentId, String confirmationToken) {
    return intentId.equals(token(locationId, confirmationToken).getPaymentIntent());
  }

  private ConfirmationToken token(UUID locationId, String confirmationToken) {
    StripeAccount account = clients.account(locationId);
    try {
      return account
          .client()
          .v1()
          .confirmationTokens()
          .retrieve(
              confirmationToken,
              ConfirmationTokenRetrieveParams.builder().build(),
              account.options());
    } catch (InvalidRequestException e) {
      throw refusedOr("read the card for a payment", e);
    } catch (StripeException e) {
      throw failed("read the card for a payment", e);
    }
  }

  /**
   * Sets a PaymentIntent's amount and confirms it with the customer's confirmation token (KAN-238),
   * as Stripe's server-side confirmation does. Retrying with the same key repeats nothing.
   *
   * @param locationId the location whose account owns it
   * @param intentId the intent
   * @param amount the order's total, its card's surcharge included
   * @param confirmationToken what the customer entered, from Stripe.js
   * @param customerId Stripe's id for the customer whose saved card this is, or who saves it; empty
   *     for a card that is not kept
   * @param idempotencyKey the same for every retry of this confirmation
   * @return the intent after the confirmation, which may still need the customer's bank
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_CARD_REFUSED} for a declined card
   *     or an expired token, {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public Intent confirm(
      UUID locationId,
      String intentId,
      Money amount,
      String confirmationToken,
      Optional<String> customerId,
      String idempotencyKey) {
    StripeAccount account = clients.chargingAccount(locationId);
    long minorUnits = ReportedPayment.minorUnits(amount);
    PaymentIntentUpdateParams.Builder update =
        PaymentIntentUpdateParams.builder().setAmount(minorUnits);
    // Stripe takes a saved card only for its own customer.
    customerId.ifPresent(update::setCustomer);
    try {
      // The amount is part of the key, so a retry that collects a different total never reuses
      // a key Stripe saw with other parameters.
      account
          .client()
          .v1()
          .paymentIntents()
          .update(
              intentId,
              update.build(),
              account.options("%s-amount-%d".formatted(idempotencyKey, minorUnits)));
      return view(
          account
              .client()
              .v1()
              .paymentIntents()
              .confirm(
                  intentId,
                  PaymentIntentConfirmParams.builder()
                      .setConfirmationToken(confirmationToken)
                      .build(),
                  account.options(idempotencyKey)));
    } catch (CardException e) {
      LOG.info("Stripe declined the card for payment {} (code {})", intentId, e.getCode());
      throw refused();
    } catch (InvalidRequestException e) {
      // Here a missing resource is the intent, not the card, so only a refused token is the
      // customer's to enter again.
      if (TOKEN_PARAM.equals(e.getParam())) {
        throw refused();
      }
      throw failed("confirm payment %s".formatted(intentId), e);
    } catch (StripeException e) {
      throw failed("confirm payment %s".formatted(intentId), e);
    }
  }

  /**
   * Finishes a payment only this server may confirm, once the customer's bank approved it
   * (KAN-330). It charges the card the last {@link #confirm} priced and takes no new one.
   *
   * @param locationId the location whose account owns it
   * @param intentId the intent, waiting for its confirmation after the bank's approval
   * @param idempotencyKey the same for every retry of this confirmation
   * @return the intent after the confirmation
   * @throws DomainException with the codes of {@link #confirm}
   */
  public Intent confirmApproved(UUID locationId, String intentId, String idempotencyKey) {
    StripeAccount account = clients.chargingAccount(locationId);
    try {
      return view(
          account
              .client()
              .v1()
              .paymentIntents()
              .confirm(
                  intentId,
                  PaymentIntentConfirmParams.builder().setUseStripeSdk(true).build(),
                  account.options(idempotencyKey)));
    } catch (CardException e) {
      LOG.info("Stripe declined the card for payment {} (code {})", intentId, e.getCode());
      throw refused();
    } catch (StripeException e) {
      throw failed("confirm payment %s".formatted(intentId), e);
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
      StripeAccount account = clients.accountOf(locationId, intentId);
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

  private static PaymentIntent fetch(
      StripeAccount account, String intentId, PaymentIntentRetrieveParams params)
      throws StripeException {
    return account.client().v1().paymentIntents().retrieve(intentId, params, account.options());
  }

  private static Intent view(PaymentIntent intent) {
    return new Intent(reported(intent), intent.getClientSecret());
  }

  /**
   * A PaymentIntent as a provider report, from an API answer or a webhook's event.
   *
   * @param intent the intent
   * @return the report
   * @throws IllegalArgumentException when a field the report needs is missing
   */
  public static ReportedPayment reported(PaymentIntent intent) {
    if (intent.getId() == null
        || intent.getStatus() == null
        || intent.getAmount() == null
        || intent.getCurrency() == null) {
      throw new IllegalArgumentException(
          "The Stripe payment has no id, status, amount or currency");
    }
    PaymentStatus status = PaymentStatus.fromStripe(intent.getStatus());
    return new ReportedPayment(
        intent.getId(),
        status,
        // What the card was really charged, where that was less than asked for.
        status == PaymentStatus.SUCCEEDED && intent.getAmountReceived() != null
            ? intent.getAmountReceived()
            : intent.getAmount(),
        Optional.ofNullable(intent.getAmountDetails())
            .map(PaymentIntent.AmountDetails::getTip)
            .map(PaymentIntent.AmountDetails.Tip::getAmount)
            .orElse(0L),
        Currency.getInstance(intent.getCurrency().toUpperCase(Locale.ROOT)),
        intent.getMetadata() == null ? Map.of() : intent.getMetadata(),
        StripeCards.onReader(intent.getLatestChargeObject()));
  }

  /** A token Stripe does not have, or refuses as expired or used, is the customer's to redo. */
  private static DomainException refusedOr(String what, InvalidRequestException e) {
    if (RESOURCE_MISSING.equals(e.getCode()) || TOKEN_PARAM.equals(e.getParam())) {
      LOG.info("Stripe refused the card details to {} (code {})", what, e.getCode());
      return refused();
    }
    return failed(what, e);
  }

  private static DomainException refused() {
    return new DomainException(
        PaymentErrorCode.PAYMENT_CARD_REFUSED,
        "The card was not accepted. Enter the card again or try another one.");
  }

  private static DomainException failed(String what, StripeException e) {
    if (AMOUNT_TOO_SMALL.equals(e.getCode())) {
      LOG.info("Stripe could not {}: the amount is below its minimum", what);
      return new DomainException(
          PaymentErrorCode.PAYMENT_AMOUNT_TOO_SMALL,
          "The total is too small to pay by card. Add an item or choose another way to pay.");
    }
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
   * @param serverConfirmsOnly whether only this server may confirm it, for an order whose card may
   *     be surcharged (KAN-330)
   */
  public record NewIntent(
      UUID tenantId,
      UUID orderId,
      UUID locationId,
      String orderNumber,
      Money amount,
      Money applicationFee,
      boolean serverConfirmsOnly) {}

  /**
   * The card behind a confirmation token.
   *
   * @param funding how it is funded
   * @param kept whether it is one of the customer's saved cards, or they asked to save it
   */
  public record EnteredCard(CardFunding funding, boolean kept) {}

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

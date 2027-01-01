package dev.manish.dishpatch.payment.infrastructure;

import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.PermissionException;
import com.stripe.exception.StripeException;
import com.stripe.model.CustomerSession;
import com.stripe.model.PaymentMethod;
import com.stripe.param.CustomerCreateParams;
import com.stripe.param.CustomerPaymentMethodListParams;
import com.stripe.param.CustomerSessionCreateParams;
import com.stripe.param.CustomerSessionCreateParams.Components;
import com.stripe.param.CustomerSessionCreateParams.Components.MobilePaymentElement;
import com.stripe.param.CustomerSessionCreateParams.Components.PaymentElement;
import com.stripe.param.CustomerSessionCreateParams.Components.PaymentElement.Features;
import com.stripe.param.SetupIntentCreateParams;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.CardForm;
import dev.manish.dishpatch.payment.domain.SavedCard;
import dev.manish.dishpatch.payment.domain.SavedCardSession;
import dev.manish.dishpatch.payment.infrastructure.StripeClients.StripeAccount;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Stripe customers and their saved cards on the connected accounts (KAN-113). With direct charges
 * both belong to the account the payment is made on, so every call names it in the {@code
 * Stripe-Account} header. A customer the account no longer has reads as empty, so the caller can
 * make another.
 *
 * <p>Only the brand, the last four digits and the expiry are read, to show a card to its owner.
 * They are never stored or logged.
 */
@Component
public class StripeCustomers {

  private static final Logger LOG = LoggerFactory.getLogger(StripeCustomers.class);

  /** Stripe's error code for an object its account does not have. */
  private static final String RESOURCE_MISSING = "resource_missing";

  /** The most cards Stripe lists at once, and more than anyone saves. */
  private static final long MOST_CARDS = 100;

  /**
   * Creates a customer. It carries no name or email: the restaurant's own Stripe account would keep
   * them, and saved cards don't need them.
   *
   * @param account the connected account
   * @param tenantId the restaurant
   * @param userId the signed-in customer, kept in the metadata
   * @param idempotencyKey the same for every retry
   * @return Stripe's id, such as {@code cus_123}
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public String create(StripeAccount account, UUID tenantId, UUID userId, String idempotencyKey) {
    try {
      return account
          .client()
          .v1()
          .customers()
          .create(
              CustomerCreateParams.builder()
                  .putMetadata("tenantId", tenantId.toString())
                  .putMetadata("userId", userId.toString())
                  .build(),
              account.options(idempotencyKey))
          .getId();
    } catch (StripeException e) {
      throw failed("create a customer", e);
    }
  }

  /**
   * Lets Stripe's payment form show a customer's saved cards, remove one, and ask whether to save
   * the card just entered. Stripe's form keeps the customer's answer, so nothing is saved without
   * it.
   *
   * @param account the connected account
   * @param customerId Stripe's id for the customer
   * @param form the form the session is for; it opens no other
   * @return the session, or empty when the account no longer has the customer
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public Optional<SavedCardSession> openSession(
      StripeAccount account, String customerId, CardForm form) {
    try {
      CustomerSession session =
          account
              .client()
              .v1()
              .customerSessions()
              .create(
                  CustomerSessionCreateParams.builder()
                      .setCustomer(customerId)
                      .setComponents(savedCardsIn(form))
                      .build(),
                  account.options());
      return Optional.of(
          new SavedCardSession(
              customerId,
              session.getClientSecret(),
              Instant.ofEpochSecond(session.getExpiresAt())));
    } catch (StripeException e) {
      return missingOr("open a saved card session", e);
    }
  }

  /** Both forms offer the same: use a saved card, remove one, and save a new one if asked to. */
  private static Components savedCardsIn(CardForm form) {
    return switch (form) {
      case WEB ->
          Components.builder()
              .setPaymentElement(
                  PaymentElement.builder().setEnabled(true).setFeatures(savedCards()).build())
              .build();
      case APP ->
          Components.builder()
              .setMobilePaymentElement(
                  MobilePaymentElement.builder()
                      .setEnabled(true)
                      .setFeatures(
                          MobilePaymentElement.Features.builder()
                              .setPaymentMethodRedisplay(
                                  MobilePaymentElement.Features.PaymentMethodRedisplay.ENABLED)
                              .setPaymentMethodSave(
                                  MobilePaymentElement.Features.PaymentMethodSave.ENABLED)
                              .setPaymentMethodRemove(
                                  MobilePaymentElement.Features.PaymentMethodRemove.ENABLED)
                              .build())
                      .build())
              .build();
    };
  }

  /** Cards are saved for the customer's own later orders, never to charge while they are away. */
  private static Features savedCards() {
    return Features.builder()
        .setPaymentMethodRedisplay(Features.PaymentMethodRedisplay.ENABLED)
        .setPaymentMethodSave(Features.PaymentMethodSave.ENABLED)
        .setPaymentMethodSaveUsage(Features.PaymentMethodSaveUsage.ON_SESSION)
        .setPaymentMethodRemove(Features.PaymentMethodRemove.ENABLED)
        .build();
  }

  /**
   * Starts saving a card without a payment, with a SetupIntent.
   *
   * @param account the connected account
   * @param customerId Stripe's id for the customer
   * @return the secret the browser finishes it with, or empty when the account no longer has the
   *     customer
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public Optional<String> startSetup(StripeAccount account, String customerId) {
    try {
      return Optional.of(
          account
              .client()
              .v1()
              .setupIntents()
              .create(
                  SetupIntentCreateParams.builder()
                      .setCustomer(customerId)
                      .setUsage(SetupIntentCreateParams.Usage.ON_SESSION)
                      .addAllowedPaymentMethodType(
                          SetupIntentCreateParams.AllowedPaymentMethodType.CARD)
                      .build(),
                  account.options())
              .getClientSecret());
    } catch (StripeException e) {
      return missingOr("start saving a card", e);
    }
  }

  /**
   * A customer's saved cards, newest first.
   *
   * @param account the connected account
   * @param customerId Stripe's id for the customer
   * @return the cards; none when the account no longer has the customer
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public List<SavedCard> cards(StripeAccount account, String customerId) {
    try {
      return account
          .client()
          .v1()
          .customers()
          .paymentMethods()
          .list(
              customerId,
              CustomerPaymentMethodListParams.builder()
                  .setType(CustomerPaymentMethodListParams.Type.CARD)
                  .setLimit(MOST_CARDS)
                  .build(),
              account.options())
          .getData()
          .stream()
          .map(StripeCustomers::card)
          .toList();
    } catch (StripeException e) {
      return StripeCustomers.<List<SavedCard>>missingOr("list saved cards", e).orElse(List.of());
    }
  }

  /**
   * Removes a customer's saved card.
   *
   * @param account the connected account
   * @param customerId Stripe's id for the customer
   * @param cardId Stripe's id for the card
   * @return false when it is not one of theirs
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public boolean remove(StripeAccount account, String customerId, String cardId) {
    try {
      // Read under the customer first, so nobody removes another customer's card by its id.
      account
          .client()
          .v1()
          .customers()
          .paymentMethods()
          .retrieve(customerId, cardId, account.options());
      account.client().v1().paymentMethods().detach(cardId, account.options());
      return true;
    } catch (StripeException e) {
      return StripeCustomers.<Boolean>missingOr("remove a saved card", e).orElse(false);
    }
  }

  /**
   * Deletes a customer with all their saved cards. One that is already gone counts as deleted, and
   * so does one on an account that disconnected from Dishpatch, which nothing here can reach.
   *
   * @param account the connected account
   * @param customerId Stripe's id for the customer
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public void delete(StripeAccount account, String customerId) {
    try {
      account.client().v1().customers().delete(customerId, account.options());
    } catch (PermissionException e) {
      LOG.warn(
          "Customer {} stays at Stripe: account {} is no longer connected (request {})",
          customerId,
          account.accountId(),
          e.getRequestId());
    } catch (StripeException e) {
      missingOr("delete a customer", e);
    }
  }

  private static SavedCard card(PaymentMethod method) {
    PaymentMethod.Card card = method.getCard();
    return new SavedCard(
        method.getId(), card.getBrand(), card.getLast4(), card.getExpMonth(), card.getExpYear());
  }

  private static <T> Optional<T> missingOr(String what, StripeException e) {
    if (e instanceof InvalidRequestException && RESOURCE_MISSING.equals(e.getCode())) {
      LOG.info("Stripe has no such customer or card to {} (request {})", what, e.getRequestId());
      return Optional.empty();
    }
    throw failed(what, e);
  }

  private static DomainException failed(String what, StripeException e) {
    LOG.warn("Stripe could not {} (request {}, code {})", what, e.getRequestId(), e.getCode(), e);
    return new DomainException(
        PaymentErrorCode.PAYMENT_PROVIDER_FAILED,
        "The payment provider did not answer. Please try again in a moment.");
  }
}

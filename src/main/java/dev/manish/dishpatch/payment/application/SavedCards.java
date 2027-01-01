package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.CardForm;
import dev.manish.dishpatch.payment.domain.PaymentCustomer;
import dev.manish.dishpatch.payment.domain.SavedCard;
import dev.manish.dishpatch.payment.domain.SavedCardSession;
import dev.manish.dishpatch.payment.infrastructure.PaymentCustomerRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeClients;
import dev.manish.dishpatch.payment.infrastructure.StripeClients.StripeAccount;
import dev.manish.dishpatch.payment.infrastructure.StripeCustomers;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;

/**
 * Signed-in customers' saved cards (KAN-113). Payments are direct charges, so the cards belong to
 * the connected account of the location they were saved at. The person's Stripe customer there is
 * made the first time something needs it, and only its id is kept here.
 *
 * <p>Stripe is called outside any database transaction, so a slow answer never holds a connection.
 */
@Service
public class SavedCards {

  private final Locations locations;
  private final StripeClients clients;
  private final StripeCustomers stripe;
  private final PaymentCustomerRepository customers;

  /**
   * Creates the service.
   *
   * @param locations the restaurant's locations
   * @param clients each location's connected account
   * @param stripe calls Stripe
   * @param customers the people's Stripe customers
   */
  SavedCards(
      Locations locations,
      StripeClients clients,
      StripeCustomers stripe,
      PaymentCustomerRepository customers) {
    this.locations = locations;
    this.clients = clients;
    this.stripe = stripe;
    this.customers = customers;
  }

  /**
   * Lets the checkout's payment form offer the person's saved cards and save new ones.
   *
   * @param userId the signed-in customer
   * @param locationId the location they order from
   * @param form the form they pay in
   * @return what the form needs
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} for an unknown location,
   *     {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public CardSession openSession(UUID userId, UUID locationId, CardForm form) {
    requireLocation(locationId);
    StripeAccount account = clients.chargingAccount(locationId);
    SavedCardSession session =
        withCustomer(userId, account, customer -> stripe.openSession(account, customer, form));
    return new CardSession(session, account.publishableKey(), account.accountId());
  }

  /**
   * Starts saving a card without an order, as from the person's account page.
   *
   * @param userId the signed-in customer
   * @param locationId the location to save it for
   * @return what the page needs for Stripe.js
   * @throws DomainException with the codes of {@link #openSession}
   */
  public CardSetup startSetup(UUID userId, UUID locationId) {
    requireLocation(locationId);
    StripeAccount account = clients.chargingAccount(locationId);
    String secret = withCustomer(userId, account, customer -> stripe.startSetup(account, customer));
    return new CardSetup(secret, account.publishableKey(), account.accountId());
  }

  /**
   * The person's saved cards at a location.
   *
   * @param userId the signed-in customer
   * @param locationId the location
   * @return the cards, newest first; none before they saved one
   * @throws DomainException with the codes of {@link #openSession}
   */
  public List<SavedCard> list(UUID userId, UUID locationId) {
    requireLocation(locationId);
    StripeAccount account = clients.account(locationId);
    return find(userId, account)
        .map(customer -> stripe.cards(account, customer.getExternalId()))
        .orElse(List.of());
  }

  /**
   * Removes one of the person's saved cards.
   *
   * @param userId the signed-in customer
   * @param locationId the location it was saved at
   * @param cardId Stripe's id for the card
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when they have no such card,
   *     or the codes of {@link #openSession}
   */
  public void remove(UUID userId, UUID locationId, String cardId) {
    requireLocation(locationId);
    StripeAccount account = clients.account(locationId);
    boolean removed =
        find(userId, account)
            .filter(customer -> stripe.remove(account, customer.getExternalId(), cardId))
            .isPresent();
    if (!removed) {
      throw noSuchCard();
    }
  }

  /**
   * Makes one of the person's saved cards the one that checkout offers first at this location.
   * Stripe keeps the choice, not Dishpatch.
   *
   * @param userId the signed-in customer
   * @param locationId the location it was saved at
   * @param cardId Stripe's id for the card
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when they have no such card,
   *     or the codes of {@link #openSession}
   */
  public void makeDefault(UUID userId, UUID locationId, String cardId) {
    requireLocation(locationId);
    StripeAccount account = clients.account(locationId);
    boolean changed =
        find(userId, account)
            .filter(customer -> stripe.makeDefault(account, customer.getExternalId(), cardId))
            .isPresent();
    if (!changed) {
      throw noSuchCard();
    }
  }

  private static DomainException noSuchCard() {
    return new DomainException(PlatformErrorCode.NOT_FOUND, "No such card.");
  }

  /**
   * The Stripe customer a payment with a saved card is made for.
   *
   * @param userId the signed-in customer
   * @param locationId the order's location
   * @return Stripe's id, or empty when the person has none there
   */
  Optional<String> customerId(UUID userId, UUID locationId) {
    return find(userId, clients.account(locationId)).map(PaymentCustomer::getExternalId);
  }

  /**
   * Calls Stripe for the person's customer, made first if they have none. A customer the restaurant
   * deleted in its Dashboard is replaced once.
   */
  private <T> T withCustomer(
      UUID userId, StripeAccount account, Function<String, Optional<T>> call) {
    Optional<PaymentCustomer> known = find(userId, account);
    return known
        .flatMap(customer -> call.apply(customer.getExternalId()))
        .or(() -> call.apply(register(userId, account, known)))
        .orElseThrow(() ->
            new DomainException(
                PaymentErrorCode.PAYMENT_PROVIDER_FAILED,
                "The payment provider did not answer. Please try again in a moment."));
  }

  /**
   * Makes a Stripe customer and keeps its id. Two requests at once send the same idempotency key,
   * so Stripe makes one customer and the row the other request saved holds the same id.
   */
  private String register(UUID userId, StripeAccount account, Optional<PaymentCustomer> deleted) {
    String key = "customer-%s-%s".formatted(account.accountId(), userId);
    String id =
        stripe.create(
            account,
            TenantContext.require(),
            userId,
            deleted
                .map(customer -> "%s-after-%s".formatted(key, customer.getExternalId()))
                .orElse(key));
    PaymentCustomer customer =
        deleted.orElseGet(() -> new PaymentCustomer(userId, account.accountId(), id));
    customer.replace(id);
    try {
      return customers.saveAndFlush(customer).getExternalId();
    } catch (DataIntegrityViolationException | OptimisticLockingFailureException savedMeanwhile) {
      return find(userId, account)
          .map(PaymentCustomer::getExternalId)
          .orElseThrow(() -> savedMeanwhile);
    }
  }

  private Optional<PaymentCustomer> find(UUID userId, StripeAccount account) {
    return customers.findByUserIdAndAccountId(userId, account.accountId());
  }

  private void requireLocation(UUID locationId) {
    if (!locations.isActive(locationId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location.");
    }
  }

  /**
   * What the checkout page needs to offer saved cards.
   *
   * @param session access to the person's saved cards
   * @param publishableKey the platform's Stripe.js key
   * @param stripeAccount the restaurant's connected account
   */
  public record CardSession(
      SavedCardSession session, String publishableKey, String stripeAccount) {}

  /**
   * What the page needs to save a card without an order.
   *
   * @param clientSecret the SetupIntent's secret, for this person's browser only
   * @param publishableKey the platform's Stripe.js key
   * @param stripeAccount the restaurant's connected account
   */
  public record CardSetup(String clientSecret, String publishableKey, String stripeAccount) {

    /** Leaves the client secret out of logs. */
    @Override
    public String toString() {
      return "CardSetup[stripeAccount=%s]".formatted(stripeAccount);
    }
  }
}

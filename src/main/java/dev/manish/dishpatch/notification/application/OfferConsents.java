package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.identity.AccountEmailChanged;
import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.notification.domain.OfferConsent;
import dev.manish.dishpatch.notification.domain.OfferConsent.Place;
import dev.manish.dishpatch.notification.domain.OfferStopLink;
import dev.manish.dishpatch.notification.infrastructure.OfferConsentRepository;
import dev.manish.dishpatch.notification.infrastructure.OfferStopLinkRepository;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Who wants the restaurant's offers by email (KAN-514). The choice belongs to an address at one
 * restaurant, so it is the same at checkout without an account, in the account and behind the link
 * in an email. Nobody gets offers before they said yes, and a no stands until they say yes again.
 */
@Service
public class OfferConsents {

  private final OfferConsentRepository consents;
  private final OfferStopLinkRepository links;
  private final OrderLookup orders;
  private final CustomerContacts customers;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param consents reads and saves the choices
   * @param links reads and saves the links that stop offers
   * @param orders reads whose order it is
   * @param customers reads an account's address
   * @param clock the time of a choice
   */
  OfferConsents(
      OfferConsentRepository consents,
      OfferStopLinkRepository links,
      OrderLookup orders,
      CustomerContacts customers,
      Clock clock) {
    this.consents = consents;
    this.links = links;
    this.orders = orders;
    this.customers = customers;
    this.clock = clock;
  }

  /**
   * Whether offers may go to an address.
   *
   * @param email the address, in any case
   * @return true while the person there wants them
   */
  @Transactional(readOnly = true)
  public boolean wants(String email) {
    return consents
        .findByEmail(OfferConsent.normal(email))
        .map(OfferConsent::isAgreed)
        .orElse(false);
  }

  /**
   * How many people want offers.
   *
   * @return the count
   */
  @Transactional(readOnly = true)
  public long readers() {
    return consents.countByAgreedTrue();
  }

  /**
   * Records a choice made on the website.
   *
   * @param email the address, in any case
   * @param wanted whether they want offers
   * @param via where they chose
   */
  @Transactional
  public void choose(String email, boolean wanted, Place via) {
    Optional<OfferConsent> stored = consents.findByEmail(OfferConsent.normal(email));
    if (stored.isPresent()) {
      OfferConsent consent = stored.get();
      if (wanted) {
        consent.agree(via, clock.instant());
      } else {
        consent.stop(clock.instant());
      }
      consents.saveAndFlush(consent);
    } else if (wanted) {
      consents.saveAndFlush(new OfferConsent(email, via, clock.instant()));
    }
  }

  /**
   * Records the yes ticked at checkout, for the address the order is for. Runs in a task, so two
   * orders at once from a new guest never stand in each other's way: the second tries again.
   *
   * @param orderId the order
   */
  @Transactional
  public void agreedWith(UUID orderId) {
    orders
        .find(orderId)
        .flatMap(this::emailOf)
        .ifPresent(email -> choose(email, true, Place.CHECKOUT));
  }

  /**
   * A new link that stops offers to an address.
   *
   * @param email the address, in any case
   * @return the link's token, which is not kept
   */
  @Transactional
  public String newStopLink(String email) {
    String token = OpaqueTokens.generate();
    links.save(new OfferStopLink(OfferConsent.normal(email), OpaqueTokens.hash(token)));
    return token;
  }

  /**
   * Stops offers, or starts them again after a stop by mistake, by the link in an email.
   *
   * @param token the link's token
   * @param wanted whether they want offers
   * @return the address it was about
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} for a token nobody was sent
   */
  @Transactional
  public String chooseByLink(String token, boolean wanted) {
    String email =
        links
            .findByTokenHash(OpaqueTokens.hash(token))
            .map(OfferStopLink::getEmail)
            .orElseThrow(
                () -> new DomainException(PlatformErrorCode.NOT_FOUND, "This link isn't known."));
    choose(email, wanted, Place.EMAIL_LINK);
    return email;
  }

  /**
   * Takes a person's choice along to the new address of their account. When somebody at the new
   * address already chose, that choice stands.
   *
   * @param event the change
   */
  @EventListener
  @Transactional
  public void onAccountEmailChanged(AccountEmailChanged event) {
    consents
        .findByEmail(OfferConsent.normal(event.from()))
        .ifPresent(consent -> {
          if (consents.findByEmail(OfferConsent.normal(event.to())).isPresent()) {
            consents.delete(consent);
          } else {
            consent.moveTo(event.to());
            consents.saveAndFlush(consent);
          }
        });
    links.moveTo(OfferConsent.normal(event.from()), OfferConsent.normal(event.to()));
  }

  private Optional<String> emailOf(OrderView order) {
    return order
        .guest()
        .flatMap(OrderView.Guest::email)
        .or(() -> order.customerId().flatMap(customers::find).map(CustomerContacts.Contact::email));
  }
}

package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.CardPayments;
import dev.manish.dishpatch.location.CardPayments.CardSetup;
import dev.manish.dishpatch.location.domain.LocationSettings;
import dev.manish.dishpatch.location.domain.LocationSettings.PaymentMethods;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * How customers may pay a location now: what its settings switch on, without online payment while
 * its payment account cannot charge (KAN-219). The storefront and checkout both ask here, so they
 * always agree. The answer is not cached here, so an order counts a change to the account at once.
 * Browsers may keep the public location for a minute (its {@code Cache-Control}), so a page can
 * offer a card that long after Stripe stopped it; the order is then refused before it is written.
 * The saved settings stay as the owner left them.
 */
@Component
public class AcceptedPayments {

  private final CardPayments cards;

  /**
   * Creates the lookup.
   *
   * @param cards whether a location's payment account can charge
   */
  AcceptedPayments(CardPayments cards) {
    this.cards = cards;
  }

  /**
   * How customers may pay a location now.
   *
   * @param locationId the location
   * @param settings its saved settings
   * @return the methods it accepts, and what a card is collected with
   */
  Accepted now(UUID locationId, LocationSettings settings) {
    PaymentMethods saved = settings.paymentMethods();
    Optional<CardSetup> card = saved.online() ? cards.setup(locationId) : Optional.empty();
    return new Accepted(
        new PaymentMethods(card.isPresent(), saved.cashOnDelivery(), saved.cashOnPickup()), card);
  }

  /**
   * How customers may pay a location now.
   *
   * @param methods the methods it accepts
   * @param card what a card is collected with; there exactly when it accepts online payment
   */
  public record Accepted(PaymentMethods methods, Optional<CardSetup> card) {}
}

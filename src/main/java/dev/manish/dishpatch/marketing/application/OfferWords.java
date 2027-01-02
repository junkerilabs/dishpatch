package dev.manish.dishpatch.marketing.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.marketing.domain.EmailOffer;
import dev.manish.dishpatch.marketing.domain.EmailTerms;
import dev.manish.dishpatch.marketing.infrastructure.OpenLocations;
import dev.manish.dishpatch.menu.OrderableMenu;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Says in words what an automatic email gives, the same in the email, its test and the admin. */
@Component
class OfferWords {

  private final OrderableMenu menu;
  private final LocationProfiles locations;
  private final OpenLocations open;

  /**
   * Creates the component.
   *
   * @param menu names the free dish
   * @param locations the location's currency
   * @param open the restaurant's open locations
   */
  OfferWords(OrderableMenu menu, LocationProfiles locations, OpenLocations open) {
    this.menu = menu;
    this.locations = locations;
    this.open = open;
  }

  /**
   * What a guest gets.
   *
   * @param offer the offer
   * @param locationId the location the email is from
   * @return the words, such as {@code 15% off your next order}; empty for no offer and for a dish
   *     that left the menu
   */
  Optional<String> gift(EmailOffer offer, UUID locationId) {
    return switch (offer.type()) {
      case NONE -> Optional.empty();
      case PERCENT_OFF ->
          Optional.of(
              "%s%% off your next order"
                  .formatted(offer.percentOff().stripTrailingZeros().toPlainString()));
      case AMOUNT_OFF ->
          Optional.of(
              "%s off your next order".formatted(amount(offer.amountOff(), currency(locationId))));
      case FREE_DISH ->
          Optional.ofNullable(offer.freeItemId())
              .flatMap(itemId -> dish(itemId, locationId))
              .map("A free %s"::formatted);
    };
  }

  /**
   * What an order needs for the code to work.
   *
   * @param terms the terms
   * @param locationId the location the email is from
   * @return the words, or empty when any order will do
   */
  Optional<String> rule(EmailTerms terms, UUID locationId) {
    Optional<String> minimum =
        Optional.ofNullable(terms.minimumOrder())
            .map(amount ->
                "On orders of %s or more".formatted(amount(amount, currency(locationId))));
    if (terms.offer().type() != EmailOffer.Type.FREE_DISH) {
      return minimum;
    }
    return Optional.of(
        minimum
            .map("Add it to your order first. %s"::formatted)
            .orElse("Add it to your order, and the code makes it free"));
  }

  /**
   * A dish's name.
   *
   * @param itemId the dish
   * @param locationId the location to look at first
   * @return its name on that location's menu or another open one's, or empty when none has it
   */
  Optional<String> dish(UUID itemId, UUID locationId) {
    return named(itemId, locationId)
        .or(() ->
            others(locationId).stream()
                .map(other -> named(itemId, other))
                .flatMap(Optional::stream)
                .findFirst());
  }

  private List<UUID> others(UUID locationId) {
    return open.oldestFirst().stream().filter(other -> !other.equals(locationId)).toList();
  }

  private Optional<String> named(UUID itemId, UUID locationId) {
    return Optional.ofNullable(menu.items(locationId).get(itemId)).map(OrderableMenu.Item::name);
  }

  private Currency currency(UUID locationId) {
    return locations.find(locationId).map(LocationProfile::currency).orElseThrow();
  }

  /** An amount as people write it: {@code $5}, and {@code $4.50} when there are cents. */
  private static String amount(BigDecimal amount, Currency currency) {
    NumberFormat format = NumberFormat.getCurrencyInstance(Locale.US);
    format.setCurrency(currency);
    if (amount.stripTrailingZeros().scale() <= 0) {
      format.setMaximumFractionDigits(0);
    }
    return format.format(amount);
  }
}

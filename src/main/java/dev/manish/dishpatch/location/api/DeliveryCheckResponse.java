package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.LocationOrdering.ZoneTerms;
import dev.manish.dishpatch.location.application.DeliveryQuote;
import dev.manish.dishpatch.shared.Money;
import java.util.UUID;

/**
 * Whether a location delivers to a place, and on what terms.
 *
 * @param deliverable whether it delivers there
 * @param reason why not, left out when it does
 * @param zone the cheapest zone that covers the place, left out when not deliverable
 * @param deliveryFee the delivery fee there, left out when not deliverable
 * @param minOrderAmount the smallest subtotal for delivery there, left out when not deliverable
 */
public record DeliveryCheckResponse(
    boolean deliverable,
    DeliveryQuote.Reason reason,
    Zone zone,
    Money deliveryFee,
    Money minOrderAmount) {

  static DeliveryCheckResponse of(DeliveryQuote quote) {
    if (!quote.deliverable()) {
      return new DeliveryCheckResponse(false, quote.reason(), null, null, null);
    }
    // The order's size is not known yet, so this is the cheapest zone; checkout uses the next one
    // when the order is below its minimum.
    ZoneTerms zone = quote.zones().getFirst();
    return new DeliveryCheckResponse(
        true,
        null,
        new Zone(zone.zoneId(), zone.zoneName()),
        zone.deliveryFee(),
        zone.minOrderAmount());
  }

  /**
   * The zone that applies.
   *
   * @param id the zone id
   * @param name its name
   */
  public record Zone(UUID id, String name) {}
}

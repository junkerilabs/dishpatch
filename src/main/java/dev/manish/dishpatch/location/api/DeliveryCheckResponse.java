package dev.manish.dishpatch.location.api;

import dev.manish.dishpatch.location.application.DeliveryQuote;
import dev.manish.dishpatch.shared.Money;
import java.util.UUID;

/**
 * Whether a location delivers to a place, and on what terms.
 *
 * @param deliverable whether it delivers there
 * @param reason why not, left out when it does
 * @param zone the zone that applies, left out when not deliverable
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
    return new DeliveryCheckResponse(
        quote.deliverable(),
        quote.reason(),
        quote.deliverable() ? new Zone(quote.zoneId(), quote.zoneName()) : null,
        quote.deliveryFee(),
        quote.minOrderAmount());
  }

  /**
   * The zone that applies.
   *
   * @param id the zone id
   * @param name its name
   */
  public record Zone(UUID id, String name) {}
}

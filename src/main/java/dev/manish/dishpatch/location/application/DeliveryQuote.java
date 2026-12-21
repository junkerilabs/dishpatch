package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.shared.Money;
import java.util.UUID;

/**
 * Whether a location delivers to a place, and on what terms. The delivery provider's own quote is
 * added once a provider is connected (deferred with DoorDash).
 *
 * @param deliverable whether the location delivers there
 * @param reason why not, or null when it does
 * @param zoneId the zone that applies, or null when not deliverable
 * @param zoneName that zone's name, or null
 * @param deliveryFee the delivery fee, or null when not deliverable
 * @param minOrderAmount the smallest subtotal for delivery there, or null when not deliverable
 */
public record DeliveryQuote(
    boolean deliverable,
    Reason reason,
    UUID zoneId,
    String zoneName,
    Money deliveryFee,
    Money minOrderAmount) {

  /** Why a location does not deliver to a place. */
  public enum Reason {
    /** The location takes no delivery orders. */
    DELIVERY_NOT_OFFERED,
    /** The place is in none of the location's delivery zones. */
    OUTSIDE_DELIVERY_ZONES
  }

  /**
   * A place the location does not deliver to.
   *
   * @param reason why not
   * @return the answer
   */
  static DeliveryQuote refused(Reason reason) {
    return new DeliveryQuote(false, reason, null, null, null, null);
  }
}

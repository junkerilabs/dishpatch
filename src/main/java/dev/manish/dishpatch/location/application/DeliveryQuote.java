package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.LocationOrdering.ZoneTerms;
import java.util.List;

/**
 * Whether a location delivers to a place, and on what terms. The delivery provider's own quote is
 * added once a provider is connected (deferred with DoorDash).
 *
 * @param deliverable whether the location delivers there
 * @param reason why not, or null when it does
 * @param zones the terms of every zone that covers the place, cheapest delivery fee first; empty
 *     when not deliverable
 */
public record DeliveryQuote(boolean deliverable, Reason reason, List<ZoneTerms> zones) {

  /** Copies the zones. */
  public DeliveryQuote {
    zones = List.copyOf(zones);
  }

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
    return new DeliveryQuote(false, reason, List.of());
  }
}

package dev.manish.dishpatch.order;

/** Where a delivery by a provider's driver stands, in the order it goes through them. */
public enum DeliveryStatus {
  /** Being booked; the provider has not confirmed it yet. */
  REQUESTED,
  /** Booked, and the provider is looking for a driver. */
  WAITING_FOR_DRIVER,
  /** A driver took it and is on the way to the restaurant. */
  DRIVER_ASSIGNED,
  /** The driver is at the restaurant. */
  DRIVER_AT_PICKUP,
  /** The driver has the order. */
  PICKED_UP,
  /** The driver is at the customer's. */
  DRIVER_AT_DROPOFF,
  /** The order arrived. Final. */
  DELIVERED,
  /** Called off, by the restaurant or the provider. Final. */
  CANCELLED,
  /** Not booked, as far as Dishpatch knows, so the restaurant delivers it another way. */
  FAILED;

  /**
   * Whether nothing can change any more.
   *
   * @return true once delivered or cancelled. A failed booking is not final: when the provider's
   *     answer was lost, it may turn out to have gone through
   */
  public boolean isFinal() {
    return this == DELIVERED || this == CANCELLED;
  }

  /**
   * Whether a report of a status moves a delivery on. Reports can come late, twice or out of order,
   * so only a later status counts and a final one stays.
   *
   * @param next the reported status
   * @return true when the delivery moves to it
   */
  public boolean movesTo(DeliveryStatus next) {
    return this == FAILED
        ? next != REQUESTED && next != FAILED
        : !isFinal() && next.compareTo(this) > 0;
  }
}

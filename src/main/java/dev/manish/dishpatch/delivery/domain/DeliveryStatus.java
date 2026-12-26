package dev.manish.dishpatch.delivery.domain;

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
  /** The provider would not take it, so the restaurant delivers it another way. Final. */
  FAILED;

  /**
   * Whether nothing can change any more.
   *
   * @return true once delivered, cancelled or failed
   */
  public boolean isFinal() {
    return this == DELIVERED || this == CANCELLED || this == FAILED;
  }

  /**
   * Whether a report of a status moves a delivery on. Reports can come late, twice or out of order,
   * so only a later status counts and a final one stays.
   *
   * @param next the reported status
   * @return true when the delivery moves to it
   */
  public boolean movesTo(DeliveryStatus next) {
    return !isFinal() && next.compareTo(this) > 0;
  }
}

package dev.manish.dishpatch.notification.domain;

/** The emails about the time of an order for later (KAN-301). */
public enum TimeEmail {
  /**
   * Staff moved the order to another time. The customer has to know, so they cannot turn it off.
   */
  MOVED,
  /** The order is coming up. A location or a customer that turned updates off gets none. */
  REMINDER
}

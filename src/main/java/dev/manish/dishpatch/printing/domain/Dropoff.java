package dev.manish.dishpatch.printing.domain;

/** How the driver hands over a delivery. */
public enum Dropoff {
  /** The customer did not say. */
  UNSPECIFIED,
  /** Leave the order at the door. */
  LEAVE_AT_DOOR,
  /** Hand the order to the customer. */
  HAND_TO_CUSTOMER
}

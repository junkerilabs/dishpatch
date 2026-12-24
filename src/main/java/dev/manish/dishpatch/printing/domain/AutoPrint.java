package dev.manish.dishpatch.printing.domain;

/** When a location's orders print without anyone pressing print. */
public enum AutoPrint {
  /** Never; staff print by hand. */
  OFF,
  /** As soon as the order is placed and paid for, as the legacy backend did. */
  ON_PLACED,
  /** When the order is accepted, by staff or automatically (KAN-306). */
  ON_ACCEPTED
}

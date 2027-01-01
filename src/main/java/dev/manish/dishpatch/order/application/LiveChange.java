package dev.manish.dishpatch.order.application;

import java.time.Instant;
import java.util.UUID;

/** Something a location's open screens hear of as it happens. It carries no personal data. */
public sealed interface LiveChange permits OrderChange, CallChange {

  /**
   * Where it happened.
   *
   * @return the location
   */
  UUID locationId();

  /**
   * When it happened.
   *
   * @return the time
   */
  Instant at();
}

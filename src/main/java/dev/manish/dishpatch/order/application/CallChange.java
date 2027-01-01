package dev.manish.dishpatch.order.application;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A call that began, went on or was settled, as open tills hear of it. It names the call and not
 * the caller.
 *
 * @param callId the call
 * @param locationId the location that was called
 * @param ringing whether the phone began to ring just now
 * @param at when it changed
 */
public record CallChange(UUID callId, UUID locationId, boolean ringing, Instant at)
    implements LiveChange {

  /** Checks the parts are present. */
  public CallChange {
    Objects.requireNonNull(callId, "callId");
    Objects.requireNonNull(locationId, "locationId");
    Objects.requireNonNull(at, "at");
  }
}

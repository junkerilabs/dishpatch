package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.application.CallChange;
import java.time.Instant;
import java.util.UUID;

/**
 * The data of a {@code call-changed} event. It names the call and not the caller; a till reads the
 * call for the rest.
 *
 * @param callId the call
 * @param locationId the location that was called
 * @param ringing whether the phone began to ring just now
 * @param changedAt when it changed
 */
public record CallChangeResponse(UUID callId, UUID locationId, boolean ringing, Instant changedAt) {

  /**
   * The change as the client gets it.
   *
   * @param change the change
   * @return the event data
   */
  static CallChangeResponse of(CallChange change) {
    return new CallChangeResponse(
        change.callId(), change.locationId(), change.ringing(), change.at());
  }
}

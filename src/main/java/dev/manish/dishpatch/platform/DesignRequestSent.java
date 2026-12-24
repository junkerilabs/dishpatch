package dev.manish.dishpatch.platform;

import java.util.Objects;
import java.util.UUID;

/**
 * An owner asked for a design change (KAN-312). Published in the transaction that saved the
 * request.
 *
 * @param designRequestId the new request
 */
public record DesignRequestSent(UUID designRequestId) {

  /** Checks the id is present. */
  public DesignRequestSent {
    Objects.requireNonNull(designRequestId, "designRequestId");
  }
}

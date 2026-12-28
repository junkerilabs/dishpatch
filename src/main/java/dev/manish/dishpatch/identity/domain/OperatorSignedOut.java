package dev.manish.dishpatch.identity.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * An operator signed out of the console, which also ends their work inside restaurants (KAN-349).
 *
 * @param operatorId the operator
 */
public record OperatorSignedOut(UUID operatorId) {

  /** Checks the operator is named. */
  public OperatorSignedOut {
    Objects.requireNonNull(operatorId, "operatorId");
  }
}

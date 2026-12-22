package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.security.AuditEvent;
import java.util.Objects;
import java.util.UUID;

/**
 * An operator's sign-in or session event for the platform audit log (KAN-155). These happen before
 * an operator is signed in, so they name the operator themselves.
 *
 * @param event what happened
 * @param operatorId the operator, or {@code null} when the email matched none
 */
public record OperatorAuditEvent(AuditEvent event, UUID operatorId) {

  /**
   * Checks the event is there.
   *
   * @param event what happened
   * @param operatorId the operator, or {@code null}
   */
  public OperatorAuditEvent {
    Objects.requireNonNull(event, "event");
  }
}

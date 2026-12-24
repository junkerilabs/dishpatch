package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.security.AuditEvent;
import java.util.Objects;
import java.util.UUID;

/**
 * An operator's sign-in or session event for the platform audit log (KAN-155). These happen before
 * an operator is signed in, so they name the operator themselves.
 *
 * @param event what happened
 * @param operatorId the operator who did it, or {@code null} when the email matched none; an
 *     account they did it to is the event's target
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

  /**
   * Something one operator did to an operator account.
   *
   * @param action what happened, in upper snake case
   * @param actorId who did it, and so the operator the entry is kept under
   * @param operatorId whose account
   * @return the event
   */
  public static OperatorAuditEvent onOperator(String action, UUID actorId, UUID operatorId) {
    return new OperatorAuditEvent(
        new AuditEvent(
            action, AuditEvent.Outcome.SUCCESS, actorId, "operator", operatorId.toString()),
        actorId);
  }

  /**
   * The same event with what changed.
   *
   * @param detail a few words; never a password, code or key
   * @return the event
   */
  public OperatorAuditEvent withDetail(String detail) {
    return new OperatorAuditEvent(event.withDetail(detail), operatorId);
  }
}

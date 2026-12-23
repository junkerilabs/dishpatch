package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.OperatorSecurityAlertMail;
import dev.manish.dishpatch.identity.application.OperatorSecurityAlerts.OperatorAlert;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Builds an operator security alert email when its task runs (KAN-243), from the ids the task
 * holds.
 */
public class OperatorAlertEmails {

  /** Who did it, when no signed-in operator did: a command on the server, or the event itself. */
  private static final String NO_ACTOR = "no signed-in operator";

  private final OperatorRepository operators;

  /**
   * Creates the builder.
   *
   * @param operators the operator table
   */
  public OperatorAlertEmails(OperatorRepository operators) {
    this.operators = operators;
  }

  /**
   * Builds the email for one recipient.
   *
   * @param alert the task's data
   * @return the email, or empty when the recipient is gone or no longer active, or the operator the
   *     alert is about is gone
   */
  @Transactional(readOnly = true)
  public Optional<OperatorSecurityAlertMail> build(OperatorAlert alert) {
    Optional<Operator> recipient =
        operators
            .findById(alert.recipientId())
            .filter(operator -> operator.getStatus() == UserStatus.ACTIVE);
    Optional<Operator> subject = operators.findById(alert.operatorId());
    Optional<String> event = OperatorSecurityAlerts.describe(alert.action());
    if (recipient.isEmpty() || subject.isEmpty() || event.isEmpty()) {
      return Optional.empty();
    }
    String actor =
        Optional.ofNullable(alert.actorId())
            .flatMap(operators::findById)
            .map(operator -> "%s (%s)".formatted(operator.getName(), operator.getEmail()))
            .orElse(NO_ACTOR);
    return Optional.of(
        new OperatorSecurityAlertMail(
            recipient.get().getEmail(),
            recipient.get().getName(),
            event.get(),
            subject.get().getName(),
            subject.get().getEmail(),
            actor,
            alert.at()));
  }
}

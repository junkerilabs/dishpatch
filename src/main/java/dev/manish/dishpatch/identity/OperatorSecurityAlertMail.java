package dev.manish.dishpatch.identity;

import java.time.Instant;
import java.util.Objects;

/**
 * The email that tells an operator about a security-sensitive event on an operator account.
 *
 * @param to the recipient's email address
 * @param name the recipient's name
 * @param event what happened, as a phrase that follows the operator's name, such as {@code set up
 *     an authenticator app}
 * @param operatorName the name of the operator it happened to
 * @param operatorEmail the email of the operator it happened to
 * @param actor who did it, as people read it
 * @param at when it happened
 */
public record OperatorSecurityAlertMail(
    String to,
    String name,
    String event,
    String operatorName,
    String operatorEmail,
    String actor,
    Instant at) {

  /**
   * Checks every part is present.
   *
   * @param to the recipient's email address
   * @param name the recipient's name
   * @param event what happened
   * @param operatorName the name of the operator it happened to
   * @param operatorEmail the email of the operator it happened to
   * @param actor who did it
   * @param at when it happened
   */
  public OperatorSecurityAlertMail {
    Objects.requireNonNull(to, "to");
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(event, "event");
    Objects.requireNonNull(operatorName, "operatorName");
    Objects.requireNonNull(operatorEmail, "operatorEmail");
    Objects.requireNonNull(actor, "actor");
    Objects.requireNonNull(at, "at");
  }

  /** Leaves the addresses and names out of logs. */
  @Override
  public String toString() {
    return "OperatorSecurityAlertMail[at=%s]".formatted(at);
  }
}

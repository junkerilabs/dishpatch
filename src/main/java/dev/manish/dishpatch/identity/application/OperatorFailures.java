package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorAuditEvent;
import dev.manish.dishpatch.identity.infrastructure.OperatorLockouts;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.AuditEvent.Outcome;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Counts an operator's wrong passwords and codes towards the one lockout, and writes the platform
 * audit entries, for both sign-in and the lifecycle actions (KAN-247, KAN-248), so a wrong code
 * counts, locks and is audited the same way wherever it was entered.
 */
final class OperatorFailures {

  private final OperatorLockouts lockouts;
  private final SignInProperties.Lockout lockout;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate transactions;
  private final Clock clock;

  OperatorFailures(
      OperatorLockouts lockouts,
      OperatorSignInProperties properties,
      ApplicationEventPublisher events,
      TransactionTemplate transactions,
      Clock clock) {
    this.lockouts = lockouts;
    this.lockout = properties.lockout();
    this.events = events;
    this.transactions = transactions;
    this.clock = clock;
  }

  /** Counts a wrong password or code, and audits the lock once the count reaches the threshold. */
  void countFailure(String email) {
    transactions
        .execute(status ->
            lockouts.recordFailure(
                email,
                clock.instant(),
                lockout.threshold(),
                lockout.firstLock(),
                lockout.maxLock()))
        .filter(count -> count >= lockout.threshold())
        .ifPresent(count -> audit("OPERATOR_LOCKED", Outcome.SUCCESS, "email", email, null));
  }

  /** Counts and audits a wrong code, and returns the refusal to throw. */
  DomainException wrongCode(String action, Operator operator) {
    countFailure(operator.getEmail());
    UUID operatorId = operator.getId();
    auditOperator(action, Outcome.FAILURE, operatorId, operatorId);
    return new DomainException(
        IdentityErrorCode.INVALID_SECOND_FACTOR_CODE, "The code is incorrect or was used already.");
  }

  /**
   * Audits an action on an operator. Every caller acts as a signed-in operator, so both ids are
   * required; an action with no operator behind it, such as a lockout by email, uses {@link #audit}
   * instead.
   *
   * @throws NullPointerException if either id is missing
   */
  void auditOperator(String action, Outcome outcome, UUID actorId, UUID operatorId) {
    Objects.requireNonNull(actorId, "actorId");
    Objects.requireNonNull(operatorId, "operatorId");
    audit(action, outcome, "operator", operatorId.toString(), actorId);
  }

  /** Audits an action in the platform log. */
  void audit(
      String action,
      Outcome outcome,
      String targetType,
      String targetId,
      @Nullable UUID operatorId) {
    events.publishEvent(
        new OperatorAuditEvent(
            new AuditEvent(action, outcome, operatorId, targetType, targetId), operatorId));
  }
}

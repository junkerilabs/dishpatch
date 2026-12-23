package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorAuditEvent;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.OperatorLockouts;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.AuditEvent.Outcome;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Platform operator lifecycle controls (KAN-248) and recovery-code regeneration (KAN-247): changing
 * or resetting a password, disabling or re-enabling an operator, revoking sessions, and unlocking a
 * locked account without touching its second factor.
 *
 * <p>Every action needs a fully signed-in operator (both factors, enforced by the routes) and is
 * audited in the platform log. Actions on another operator that could lock them out or take over
 * their account (password reset, disable, unlock) cannot be done to oneself, matching the
 * authenticator reset: the operator who needs help is helped by a colleague, and a stolen session
 * cannot quietly reset its own password without the current password and a fresh code.
 *
 * <p>An access token outlives the operator being disabled by a few minutes, so every action
 * rechecks that the acting operator is still active, under their row lock in the same transaction
 * as the change: a just-disabled operator cannot disable, reset or unlock anyone else with the
 * token they already hold (KAN-248).
 */
public class OperatorLifecycle {

  private final OperatorRepository operators;
  private final OperatorAuthenticators authenticators;
  private final OperatorRefreshTokens sessions;
  private final OperatorLockouts lockouts;
  private final SignInProperties.Lockout lockout;
  private final PasswordPolicy passwordPolicy;
  private final PasswordEncoder passwordEncoder;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param operators the operator table
   * @param authenticators operators' authenticator apps and recovery codes
   * @param sessions operator refresh tokens
   * @param lockouts counts wrong codes
   * @param properties the operators' lockout limits
   * @param passwordPolicy the rules a new password must meet
   * @param passwordEncoder checks and hashes passwords
   * @param events where audit events are published
   * @param transactions runs each action's writes
   * @param clock the time of each action
   */
  @SuppressWarnings("ParameterNumber") // skipcq: JAVA-R1000 the use case's collaborators
  public OperatorLifecycle(
      OperatorRepository operators,
      OperatorAuthenticators authenticators,
      OperatorRefreshTokens sessions,
      OperatorLockouts lockouts,
      OperatorSignInProperties properties,
      PasswordPolicy passwordPolicy,
      PasswordEncoder passwordEncoder,
      ApplicationEventPublisher events,
      TransactionTemplate transactions,
      Clock clock) {
    this.operators = operators;
    this.authenticators = authenticators;
    this.sessions = sessions;
    this.lockouts = lockouts;
    this.lockout = properties.lockout();
    this.passwordPolicy = passwordPolicy;
    this.passwordEncoder = passwordEncoder;
    this.events = events;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * Issues a fresh set of recovery codes for the signed-in operator, invalidating the old set
   * (KAN-247). A fresh authenticator code is required, so a stolen session alone cannot mint
   * recovery codes.
   *
   * @param operatorId the signed-in operator
   * @param code a fresh code from the authenticator app
   * @return the new recovery codes, shown only now
   * @throws DomainException with {@code OPERATOR_NOT_ACTIVE} when the operator was disabled after
   *     signing in, {@code INVALID_SECOND_FACTOR_CODE} for a wrong code, or {@code
   *     SECOND_FACTOR_NOT_SET_UP} before an authenticator is confirmed
   */
  public List<String> regenerateRecoveryCodes(UUID operatorId, String code) {
    Operator operator = requireOperator(operatorId);
    // Outer empty: the operator is no longer active. Inner empty: the code was wrong.
    Optional<Optional<List<String>>> codes =
        transactions.execute(status -> {
          if (lockedTargetForActiveActor(operatorId, operatorId).isEmpty()) {
            return Optional.empty();
          }
          if (!authenticators.isEnrolled(operatorId)) {
            throw new DomainException(
                IdentityErrorCode.SECOND_FACTOR_NOT_SET_UP, "Set up an authenticator app first.");
          }
          if (!authenticators.verify(operatorId, code)) {
            return Optional.of(Optional.empty());
          }
          return Optional.of(Optional.of(authenticators.regenerateRecoveryCodes(operatorId)));
        });
    if (codes.isEmpty()) {
      throw notActive("OPERATOR_RECOVERY_CODES_REGENERATED", operatorId, operatorId);
    }
    if (codes.get().isEmpty()) {
      throw wrongCode("OPERATOR_RECOVERY_CODE_REGENERATION_FAILED", operator);
    }
    audit("OPERATOR_RECOVERY_CODES_REGENERATED", Outcome.SUCCESS, operatorId, operatorId);
    return codes.get().get();
  }

  /**
   * Changes the signed-in operator's password. The current password and a fresh authenticator code
   * are both required, and every session ends, so the operator signs in again everywhere.
   *
   * @param operatorId the signed-in operator
   * @param currentPassword the password now
   * @param newPassword the chosen password
   * @param code a fresh code from the authenticator app
   * @throws DomainException with {@code OPERATOR_NOT_ACTIVE} when the operator was disabled after
   *     signing in, {@code CURRENT_PASSWORD_INCORRECT}, a password policy code, or {@code
   *     INVALID_SECOND_FACTOR_CODE}
   */
  public void changeOwnPassword(
      UUID operatorId, String currentPassword, String newPassword, String code) {
    Operator operator = requireOperator(operatorId);
    if (!passwordEncoder.matches(currentPassword, operator.getPasswordHash())) {
      audit("OPERATOR_PASSWORD_CHANGE", Outcome.FAILURE, operatorId, operatorId);
      throw new DomainException(
          IdentityErrorCode.CURRENT_PASSWORD_INCORRECT, "The current password is incorrect.");
    }
    passwordPolicy.check(newPassword);
    Result changed =
        transactions.execute(status -> {
          Optional<Operator> locked = lockedTargetForActiveActor(operatorId, operatorId);
          if (locked.isEmpty()) {
            return Result.ACTOR_NOT_ACTIVE;
          }
          if (!authenticators.isEnrolled(operatorId) || !authenticators.verify(operatorId, code)) {
            return Result.WRONG_CODE;
          }
          locked.get().changePassword(passwordEncoder.encode(newPassword));
          sessions.endAllSessions(operatorId);
          return Result.DONE;
        });
    if (changed == Result.ACTOR_NOT_ACTIVE) {
      throw notActive("OPERATOR_PASSWORD_CHANGED", operatorId, operatorId);
    }
    if (changed != Result.DONE) {
      throw wrongCode("OPERATOR_PASSWORD_CHANGE_FAILED", operator);
    }
    audit("OPERATOR_PASSWORD_CHANGED", Outcome.SUCCESS, operatorId, operatorId);
  }

  /**
   * Resets another operator's password and ends their sessions. Their authenticator is untouched,
   * so the new password alone still cannot sign in (KAN-248).
   *
   * @param actorId the operator doing the reset
   * @param operatorId the operator whose password is reset
   * @param newPassword the chosen password, told to the operator out of band
   * @throws DomainException with {@code OPERATOR_NOT_ACTIVE} when the actor was disabled after
   *     signing in, {@code OPERATOR_SELF_ACTION_NOT_ALLOWED} for the actor's own account, {@code
   *     NOT_FOUND} for an unknown operator, or a password policy code
   */
  public void resetPassword(UUID actorId, UUID operatorId, String newPassword) {
    requireOther(actorId, operatorId, "OPERATOR_PASSWORD_RESET");
    passwordPolicy.check(newPassword);
    Boolean done =
        transactions.execute(status -> {
          Optional<Operator> target = lockedTargetForActiveActor(actorId, operatorId);
          if (target.isEmpty()) {
            return false;
          }
          target.get().changePassword(passwordEncoder.encode(newPassword));
          sessions.endAllSessions(operatorId);
          return true;
        });
    requireDone(done, "OPERATOR_PASSWORD_RESET", actorId, operatorId);
    audit("OPERATOR_PASSWORD_RESET", Outcome.SUCCESS, actorId, operatorId);
  }

  /**
   * Disables another operator and ends their sessions, so they can no longer sign in or refresh.
   *
   * @param actorId the operator doing the disabling
   * @param operatorId the operator to disable
   * @throws DomainException with {@code OPERATOR_NOT_ACTIVE} when the actor was disabled after
   *     signing in, {@code OPERATOR_SELF_ACTION_NOT_ALLOWED} for the actor's own account, or {@code
   *     NOT_FOUND} for an unknown operator
   */
  public void disable(UUID actorId, UUID operatorId) {
    requireOther(actorId, operatorId, "OPERATOR_DISABLED");
    Boolean done =
        transactions.execute(status -> {
          Optional<Operator> target = lockedTargetForActiveActor(actorId, operatorId);
          if (target.isEmpty()) {
            return false;
          }
          target.get().disable();
          sessions.endAllSessions(operatorId);
          return true;
        });
    requireDone(done, "OPERATOR_DISABLED", actorId, operatorId);
    audit("OPERATOR_DISABLED", Outcome.SUCCESS, actorId, operatorId);
  }

  /**
   * Re-enables a disabled operator. Their old sessions stay ended; they sign in again with both
   * factors.
   *
   * @param actorId the operator doing the enabling
   * @param operatorId the operator to enable
   * @throws DomainException with {@code OPERATOR_NOT_ACTIVE} when the actor was disabled after
   *     signing in, {@code OPERATOR_SELF_ACTION_NOT_ALLOWED} for the actor's own account, or {@code
   *     NOT_FOUND} for an unknown operator
   */
  public void enable(UUID actorId, UUID operatorId) {
    requireOther(actorId, operatorId, "OPERATOR_ENABLED");
    Boolean done =
        transactions.execute(status -> {
          Optional<Operator> target = lockedTargetForActiveActor(actorId, operatorId);
          if (target.isEmpty()) {
            return false;
          }
          target.get().enable();
          return true;
        });
    requireDone(done, "OPERATOR_ENABLED", actorId, operatorId);
    audit("OPERATOR_ENABLED", Outcome.SUCCESS, actorId, operatorId);
  }

  /**
   * Ends every session of an operator, including the actor's own when they name themselves.
   *
   * @param actorId the operator revoking the sessions
   * @param operatorId whose sessions end
   * @throws DomainException with {@code OPERATOR_NOT_ACTIVE} when the actor was disabled after
   *     signing in, or {@code NOT_FOUND} for an unknown operator
   */
  public void revokeSessions(UUID actorId, UUID operatorId) {
    Boolean done =
        transactions.execute(status -> {
          if (lockedTargetForActiveActor(actorId, operatorId).isEmpty()) {
            return false;
          }
          sessions.endAllSessions(operatorId);
          return true;
        });
    requireDone(done, "OPERATOR_SESSIONS_REVOKED", actorId, operatorId);
    audit("OPERATOR_SESSIONS_REVOKED", Outcome.SUCCESS, actorId, operatorId);
  }

  /**
   * Unlocks another operator after too many wrong passwords or codes: the failure count and lock
   * are cleared and nothing else changes. The password and authenticator stay as they are, so
   * unlocking never bypasses the second factor (KAN-248).
   *
   * @param actorId the operator doing the unlocking
   * @param operatorId the locked operator
   * @throws DomainException with {@code OPERATOR_NOT_ACTIVE} when the actor was disabled after
   *     signing in, {@code OPERATOR_SELF_ACTION_NOT_ALLOWED} for the actor's own account, or {@code
   *     NOT_FOUND} for an unknown operator
   */
  public void unlock(UUID actorId, UUID operatorId) {
    requireOther(actorId, operatorId, "OPERATOR_UNLOCKED");
    Boolean done =
        transactions.execute(status -> {
          if (lockedTargetForActiveActor(actorId, operatorId).isEmpty()) {
            return false;
          }
          lockouts.clear(operatorId);
          return true;
        });
    requireDone(done, "OPERATOR_UNLOCKED", actorId, operatorId);
    audit("OPERATOR_UNLOCKED", Outcome.SUCCESS, actorId, operatorId);
  }

  /** How an action that also checks a code ended. */
  private enum Result {
    DONE,
    ACTOR_NOT_ACTIVE,
    WRONG_CODE
  }

  /**
   * Locks the acting operator's and the target's rows, in id order so two operators acting on each
   * other cannot deadlock, and checks the actor is still active. Holding the actor's lock until the
   * transaction ends means a concurrent disable either committed before this check, and is seen, or
   * waits until the action is done. The refusal is reported by the caller after the transaction, so
   * its audit entry is not rolled back with it.
   *
   * @param actorId the operator doing the action
   * @param operatorId the operator acted on, possibly the actor
   * @return the locked target, or empty when the actor is missing or no longer active
   * @throws DomainException with {@code NOT_FOUND} for an unknown target of an active actor
   */
  private Optional<Operator> lockedTargetForActiveActor(UUID actorId, UUID operatorId) {
    if (actorId.equals(operatorId)) {
      Operator self = lockedTarget(operatorId);
      return self.getStatus() == UserStatus.ACTIVE ? Optional.of(self) : Optional.empty();
    }
    boolean actorFirst = actorId.compareTo(operatorId) < 0;
    Optional<Operator> first = operators.findLockedById(actorFirst ? actorId : operatorId);
    Optional<Operator> second = operators.findLockedById(actorFirst ? operatorId : actorId);
    Optional<Operator> actor = actorFirst ? first : second;
    Optional<Operator> target = actorFirst ? second : first;
    if (actor.isEmpty() || actor.get().getStatus() != UserStatus.ACTIVE) {
      return Optional.empty();
    }
    return Optional.of(
        target.orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such operator.")));
  }

  private void requireDone(Boolean done, String action, UUID actorId, UUID operatorId) {
    if (!Boolean.TRUE.equals(done)) {
      throw notActive(action, actorId, operatorId);
    }
  }

  private DomainException notActive(String action, UUID actorId, UUID operatorId) {
    audit(action, Outcome.DENIED, actorId, operatorId);
    return new DomainException(
        IdentityErrorCode.OPERATOR_NOT_ACTIVE, "Your operator account is no longer active.");
  }

  private Operator requireOperator(UUID operatorId) {
    return operators
        .findById(operatorId)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such operator."));
  }

  private Operator lockedTarget(UUID operatorId) {
    return operators
        .findLockedById(operatorId)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such operator."));
  }

  private void requireOther(UUID actorId, UUID operatorId, String action) {
    if (actorId.equals(operatorId)) {
      audit(action, Outcome.DENIED, actorId, operatorId);
      throw new DomainException(
          IdentityErrorCode.OPERATOR_SELF_ACTION_NOT_ALLOWED,
          "Another operator has to do this for your account.");
    }
  }

  private DomainException wrongCode(String action, Operator operator) {
    transactions
        .execute(status ->
            lockouts.recordFailure(
                operator.getEmail(),
                clock.instant(),
                lockout.threshold(),
                lockout.firstLock(),
                lockout.maxLock()))
        .filter(count -> count >= lockout.threshold())
        .ifPresent(count -> audit("OPERATOR_LOCKED", Outcome.SUCCESS, null, operator.getId()));
    audit(action, Outcome.FAILURE, operator.getId(), operator.getId());
    return new DomainException(
        IdentityErrorCode.INVALID_SECOND_FACTOR_CODE, "The code is incorrect or was used already.");
  }

  private void audit(String action, Outcome outcome, UUID actorId, UUID operatorId) {
    events.publishEvent(
        new OperatorAuditEvent(
            new AuditEvent(action, outcome, actorId, "operator", operatorId.toString()), actorId));
  }
}

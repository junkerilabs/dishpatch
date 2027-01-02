package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.OperatorLockouts;
import dev.manish.dishpatch.identity.infrastructure.OperatorPasswordStepRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent.Outcome;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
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
 */
public class OperatorLifecycle {

  private final OperatorRepository operators;
  private final OperatorAuthenticators authenticators;
  private final OperatorRefreshTokens sessions;
  private final OperatorPasswordStepRepository steps;
  private final OperatorLockouts lockouts;
  private final OperatorFailures failures;
  private final PasswordPolicy passwordPolicy;
  private final PasswordEncoder passwordEncoder;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param operators the operator table
   * @param authenticators operators' authenticator apps and recovery codes
   * @param sessions operator refresh tokens
   * @param steps operators' password-step attempts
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
      OperatorPasswordStepRepository steps,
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
    this.steps = steps;
    this.lockouts = lockouts;
    this.failures = new OperatorFailures(lockouts, properties, events, transactions, clock);
    this.passwordPolicy = passwordPolicy;
    this.passwordEncoder = passwordEncoder;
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
   * @throws DomainException with {@code INVALID_SECOND_FACTOR_CODE} for a wrong code, or {@code
   *     SECOND_FACTOR_NOT_SET_UP} before an authenticator is confirmed
   */
  public List<String> regenerateRecoveryCodes(UUID operatorId, String code) {
    Operator operator = requireOperator(operatorId);
    Optional<List<String>> codes =
        transactions.execute(status -> {
          operators.findLockedById(operatorId);
          if (!authenticators.isEnrolled(operatorId)) {
            throw new DomainException(
                IdentityErrorCode.SECOND_FACTOR_NOT_SET_UP, "Set up an authenticator app first.");
          }
          if (!authenticators.verify(operatorId, code)) {
            return Optional.empty();
          }
          return Optional.of(authenticators.regenerateRecoveryCodes(operatorId));
        });
    if (codes.isEmpty()) {
      throw wrongCode("OPERATOR_RECOVERY_CODE_REGENERATION_FAILED", operator);
    }
    audit("OPERATOR_RECOVERY_CODES_REGENERATED", Outcome.SUCCESS, operatorId, operatorId);
    return codes.get();
  }

  /**
   * Changes the signed-in operator's password. The current password and a fresh authenticator code
   * are both required, and every session ends, so the operator signs in again everywhere.
   *
   * @param operatorId the signed-in operator
   * @param currentPassword the password now
   * @param newPassword the chosen password
   * @param code a fresh code from the authenticator app
   * @throws DomainException with {@code CURRENT_PASSWORD_INCORRECT}, a password policy code, or
   *     {@code INVALID_SECOND_FACTOR_CODE}
   */
  public void changeOwnPassword(
      UUID operatorId, String currentPassword, String newPassword, String code) {
    Operator operator = requireOperator(operatorId);
    if (!passwordEncoder.matches(currentPassword, operator.getPasswordHash())) {
      // A wrong current password counts towards the lock like a wrong code, so a stolen session
      // cannot guess the password at the rate limit alone.
      failures.countFailure(operator.getEmail());
      audit("OPERATOR_PASSWORD_CHANGE", Outcome.FAILURE, operatorId, operatorId);
      throw new DomainException(
          IdentityErrorCode.CURRENT_PASSWORD_INCORRECT, "The current password is incorrect.");
    }
    passwordPolicy.check(newPassword);
    Boolean changed =
        transactions.execute(status -> {
          operators.findLockedById(operatorId);
          if (!authenticators.isEnrolled(operatorId) || !authenticators.verify(operatorId, code)) {
            return false;
          }
          // Spending the code clears the persistence context, so the operator is loaded again
          // here; a change to the copy loaded before would never be written.
          operators
              .findById(operatorId)
              .orElseThrow()
              .changePassword(passwordEncoder.encode(newPassword));
          endSessionsAndAttempts(operatorId);
          return true;
        });
    if (!Boolean.TRUE.equals(changed)) {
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
   * @throws DomainException with {@code OPERATOR_SELF_ACTION_NOT_ALLOWED} for the actor's own
   *     account, {@code NOT_FOUND} for an unknown operator, or a password policy code
   */
  public void resetPassword(UUID actorId, UUID operatorId, String newPassword) {
    requireOther(actorId, operatorId, "OPERATOR_PASSWORD_RESET");
    passwordPolicy.check(newPassword);
    transactions.executeWithoutResult(status -> {
      Operator target = lockedTarget(operatorId);
      target.changePassword(passwordEncoder.encode(newPassword));
      endSessionsAndAttempts(operatorId);
    });
    audit("OPERATOR_PASSWORD_RESET", Outcome.SUCCESS, actorId, operatorId);
  }

  /**
   * Disables another operator and ends their sessions, so they can no longer sign in or refresh.
   *
   * @param actorId the operator doing the disabling
   * @param operatorId the operator to disable
   * @throws DomainException with {@code OPERATOR_SELF_ACTION_NOT_ALLOWED} for the actor's own
   *     account, or {@code NOT_FOUND} for an unknown operator
   */
  public void disable(UUID actorId, UUID operatorId) {
    requireOther(actorId, operatorId, "OPERATOR_DISABLED");
    transactions.executeWithoutResult(status -> {
      lockedTarget(operatorId).disable();
      endSessionsAndAttempts(operatorId);
    });
    audit("OPERATOR_DISABLED", Outcome.SUCCESS, actorId, operatorId);
  }

  /**
   * Re-enables a disabled operator. Their old sessions stay ended; they sign in again with both
   * factors.
   *
   * @param actorId the operator doing the enabling
   * @param operatorId the operator to enable
   * @throws DomainException with {@code OPERATOR_SELF_ACTION_NOT_ALLOWED} for the actor's own
   *     account, or {@code NOT_FOUND} for an unknown operator
   */
  public void enable(UUID actorId, UUID operatorId) {
    requireOther(actorId, operatorId, "OPERATOR_ENABLED");
    transactions.executeWithoutResult(status -> lockedTarget(operatorId).enable());
    audit("OPERATOR_ENABLED", Outcome.SUCCESS, actorId, operatorId);
  }

  /**
   * Ends every session of an operator, including the actor's own when they name themselves.
   *
   * @param actorId the operator revoking the sessions
   * @param operatorId whose sessions end
   * @throws DomainException with {@code NOT_FOUND} for an unknown operator
   */
  public void revokeSessions(UUID actorId, UUID operatorId) {
    requireActiveActor(actorId);
    transactions.executeWithoutResult(status -> {
      lockedTarget(operatorId).revokeAccessTokens();
      endSessionsAndAttempts(operatorId);
    });
    audit("OPERATOR_SESSIONS_REVOKED", Outcome.SUCCESS, actorId, operatorId);
  }

  /**
   * Unlocks another operator after too many wrong passwords or codes: the failure count and lock
   * are cleared and nothing else changes. The password and authenticator stay as they are, so
   * unlocking never bypasses the second factor (KAN-248).
   *
   * @param actorId the operator doing the unlocking
   * @param operatorId the locked operator
   * @throws DomainException with {@code OPERATOR_SELF_ACTION_NOT_ALLOWED} for the actor's own
   *     account, or {@code NOT_FOUND} for an unknown operator
   */
  public void unlock(UUID actorId, UUID operatorId) {
    requireOther(actorId, operatorId, "OPERATOR_UNLOCKED");
    transactions.executeWithoutResult(status -> {
      lockedTarget(operatorId);
      lockouts.clear(operatorId);
    });
    audit("OPERATOR_UNLOCKED", Outcome.SUCCESS, actorId, operatorId);
  }

  /**
   * Makes an operator choose a new password, in the caller's transaction: nobody knows the one set
   * here, so the account waits for an emailed link like a new one (KAN-321). Every session ends.
   *
   * @param operatorId the operator
   * @param alsoAuthenticator whether their authenticator and recovery codes go too. Since the old
   *     password went with them, it cannot set up the new authenticator
   * @throws DomainException with {@code NOT_FOUND} for an unknown operator, or {@code
   *     INVITATION_NOT_PENDING} for a disabled one, whose link would not work
   */
  void requireNewPassword(UUID operatorId, boolean alsoAuthenticator) {
    Operator target = lockedTarget(operatorId);
    if (target.getStatus() != UserStatus.ACTIVE) {
      throw new DomainException(
          IdentityErrorCode.INVITATION_NOT_PENDING,
          "The operator is disabled. Enable them before sending a link.");
    }
    target.changePassword(passwordEncoder.encode(OpaqueTokens.generate()));
    target.markInvited(clock.instant());
    operators.saveAndFlush(target);
    if (alsoAuthenticator) {
      authenticators.reset(operatorId);
    }
    endSessionsAndAttempts(operatorId);
  }

  /**
   * Ends every session and every sign-in still between its password and its second step, so a
   * password entered before the change cannot finish signing in afterwards.
   */
  private void endSessionsAndAttempts(UUID operatorId) {
    sessions.endAllSessions(operatorId);
    steps.spendAllForOperator(operatorId, clock.instant());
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

  /**
   * Refuses an actor who may no longer act: one who was disabled, locked or removed after their
   * access token was issued. The token alone would still pass the routes until it expires.
   */
  void requireActiveActor(UUID actorId) {
    boolean active =
        operators
            .findById(actorId)
            .filter(actor -> actor.getStatus() == UserStatus.ACTIVE)
            .filter(actor -> actor.getLockedUntil().filter(clock.instant()::isBefore).isEmpty())
            .isPresent();
    if (!active) {
      throw new DomainException(
          IdentityErrorCode.INVALID_CREDENTIALS, "Sign in again to continue.");
    }
  }

  void requireOther(UUID actorId, UUID operatorId, String action) {
    requireActiveActor(actorId);
    if (actorId.equals(operatorId)) {
      audit(action, Outcome.DENIED, actorId, operatorId);
      throw new DomainException(
          IdentityErrorCode.OPERATOR_SELF_ACTION_NOT_ALLOWED,
          "Another operator has to do this for your account.");
    }
  }

  private DomainException wrongCode(String action, Operator operator) {
    return failures.wrongCode(action, operator);
  }

  private void audit(String action, Outcome outcome, UUID actorId, UUID operatorId) {
    failures.auditOperator(action, outcome, actorId, operatorId);
  }
}

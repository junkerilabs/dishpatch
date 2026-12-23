package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.application.OperatorAuthenticators.Enrolment;
import dev.manish.dishpatch.identity.application.OperatorAuthenticators.StartedEnrolment;
import dev.manish.dishpatch.identity.application.SignInService.SignIn;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorAuditEvent;
import dev.manish.dishpatch.identity.domain.OperatorPasswordStep;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.OperatorLockouts;
import dev.manish.dishpatch.identity.infrastructure.OperatorPasswordStepRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.AccessTokenProperties;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.AuditEvent.Outcome;
import dev.manish.dishpatch.shared.security.IssuedAccessToken;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Platform operators sign in, refresh and sign out (KAN-155). The password check is Spring
 * Security's, on its own authentication manager over the operator table; tokens are signed with the
 * operators' own keys and audience, so they are never accepted on tenant routes. Every sign-in and
 * every refusal goes to the platform audit log.
 *
 * <p>A right password is only the first step (KAN-199). It gives a short token that proves the
 * password alone and opens nothing but the second step: setting up an authenticator app the first
 * time, and entering its code, or a recovery code, every time. Only then does the operator get a
 * session. Wrong codes count towards the same lockout as wrong passwords, and the count is cleared
 * only when both steps pass.
 *
 * <p>The password-step token belongs to one sign-in attempt and is spent once (KAN-245): a new
 * sign-in spends every earlier attempt, a successful second step spends its own, and starting
 * enrolment spends the presented token and answers with a fresh one for the confirmation. A full
 * operator token is refused on the second-step endpoints, so a stolen session cannot restart
 * enrolment. Enrolment starts and restarts are audited and limited (KAN-246).
 */
public class OperatorSignInService {

  private final AuthenticationManager authenticationManager;
  private final OperatorAccounts accounts;
  private final OperatorRepository operators;
  private final OperatorLockouts lockouts;
  private final SignInProperties.Lockout lockout;
  private final AccessTokenIssuer accessTokens;
  private static final String ROLE_PREFIX = "ROLE_";

  private final OperatorRefreshTokens sessions;
  private final OperatorAuthenticators authenticators;
  private final OperatorPasswordStepRepository steps;
  private final AccessTokenProperties accessTokenProperties;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param authenticationManager checks an operator's password; publishes no events
   * @param accounts loads operators by id for a refresh
   * @param operators the operator table
   * @param lockouts counts wrong passwords
   * @param properties the operators' lockout limits
   * @param accessTokens signs operator access tokens
   * @param sessions operator refresh tokens
   * @param authenticators operators' authenticator apps and recovery codes
   * @param steps password-step attempts, spent exactly once
   * @param accessTokenProperties how long a password-step token lasts
   * @param events where audit events are published
   * @param transactions runs the writes after a sign-in
   * @param clock the time of each attempt
   */
  @SuppressWarnings("ParameterNumber") // skipcq: JAVA-R1000 the use case's collaborators
  public OperatorSignInService(
      AuthenticationManager authenticationManager,
      OperatorAccounts accounts,
      OperatorRepository operators,
      OperatorLockouts lockouts,
      OperatorSignInProperties properties,
      AccessTokenIssuer accessTokens,
      OperatorRefreshTokens sessions,
      OperatorAuthenticators authenticators,
      OperatorPasswordStepRepository steps,
      AccessTokenProperties accessTokenProperties,
      ApplicationEventPublisher events,
      TransactionTemplate transactions,
      Clock clock) {
    this.authenticationManager = authenticationManager;
    this.accounts = accounts;
    this.operators = operators;
    this.lockouts = lockouts;
    this.lockout = properties.lockout();
    this.accessTokens = accessTokens;
    this.sessions = sessions;
    this.authenticators = authenticators;
    this.steps = steps;
    this.accessTokenProperties = accessTokenProperties;
    this.events = events;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * Checks an operator's email and password, the first sign-in step.
   *
   * @param email the email, in any case
   * @param password the password
   * @return the token for the second step, and which second step comes next
   * @throws DomainException with {@code INVALID_CREDENTIALS} for a wrong email or password, or a
   *     locked or disabled account; the answer is the same for each so it reveals nothing
   */
  public PasswordStep signIn(String email, String password) {
    String normalized = User.normalizeEmail(email);
    UUID operatorId;
    try {
      operatorId =
          UUID.fromString(
              authenticationManager
                  .authenticate(
                      UsernamePasswordAuthenticationToken.unauthenticated(normalized, password))
                  .getName());
    } catch (LockedException e) {
      throw refused("OPERATOR_SIGN_IN_WHILE_LOCKED", normalized);
    } catch (DisabledException e) {
      throw refused("OPERATOR_SIGN_IN_WHILE_DISABLED", normalized);
    } catch (AuthenticationException e) {
      countFailure(normalized);
      throw refused("OPERATOR_SIGN_IN_FAILED", normalized);
    }
    auditOperator("OPERATOR_PASSWORD_ACCEPTED", Outcome.SUCCESS, operatorId, operatorId);
    return new PasswordStep(
        newPasswordStepToken(operatorId),
        authenticators.isEnrolled(operatorId)
            ? NextStep.ENTER_CODE
            : NextStep.SET_UP_AUTHENTICATOR);
  }

  /**
   * Starts setting up an authenticator app, or starts over with a new secret. The presented
   * password-step token is spent and a fresh one is answered for the confirmation (KAN-245), and
   * the start or restart is audited (KAN-246).
   *
   * @param operatorId the operator whose password was right
   * @param stepId the sign-in attempt the token names
   * @return the secret, its otpauth link and QR code, and the fresh password-step token
   * @throws DomainException with {@code SECOND_FACTOR_ALREADY_SET_UP} once an authenticator is
   *     confirmed, {@code ENROLMENT_RESTART_LIMITED} after too many starts, or {@code
   *     INVALID_CREDENTIALS} when the attempt was spent or the operator may no longer sign in
   */
  public EnrolmentStep startEnrolment(UUID operatorId, UUID stepId) {
    Operator operator = signingIn(operatorId);
    requireUsableStep(operatorId, stepId);
    try {
      // The attempt is spent first, in the same transaction as the new secret: a refusal rolls
      // both back, and the audit entry is written after, so it is not rolled back with them.
      Optional<EnrolmentStep> outcome =
          transactions.execute(status -> {
            lockOperator(operatorId);
            if (authenticators.isEnrolled(operatorId)) {
              throw alreadySetUp();
            }
            if (steps.spend(stepId, operatorId, clock.instant()) != 1) {
              return Optional.empty();
            }
            StartedEnrolment enrolment = authenticators.start(operatorId, operator.getEmail());
            return Optional.of(
                new EnrolmentStep(
                    enrolment.enrolment(),
                    newPasswordStepToken(operatorId),
                    enrolment.restarted()));
          });
      EnrolmentStep started = outcome.orElseThrow(() -> signInAgain(operatorId));
      auditOperator(
          started.restarted()
              ? "OPERATOR_TOTP_ENROLMENT_RESTARTED"
              : "OPERATOR_TOTP_ENROLMENT_STARTED",
          Outcome.SUCCESS,
          operatorId,
          operatorId);
      return started;
    } catch (DomainException e) {
      if (e.code() == IdentityErrorCode.ENROLMENT_RESTART_LIMITED) {
        auditOperator(
            "OPERATOR_TOTP_ENROLMENT_RESTART_LIMITED", Outcome.DENIED, operatorId, operatorId);
        throw e;
      }
      throw outOfOrder(operatorId, e);
    }
  }

  /**
   * Confirms a new authenticator with its first code and finishes signing in.
   *
   * @param operatorId the operator whose password was right
   * @param stepId the sign-in attempt the token names
   * @param code the code from the app
   * @return the session and the recovery codes, which are shown only now
   * @throws DomainException with {@code INVALID_SECOND_FACTOR_CODE} for a wrong code, {@code
   *     SECOND_FACTOR_ALREADY_SET_UP} once confirmed, {@code SECOND_FACTOR_NOT_SET_UP} before
   *     set-up was started or after the pending secret expired, or {@code INVALID_CREDENTIALS} when
   *     the attempt was spent or the operator may no longer sign in
   */
  public ConfirmedSignIn confirmEnrolment(UUID operatorId, UUID stepId, String code) {
    Operator operator = signingIn(operatorId);
    requireUsableStep(operatorId, stepId);
    Optional<ConfirmedSignIn> confirmed;
    try {
      // One transaction: the attempt is spent first, then the code confirms the enrolment and
      // the session starts. A wrong code or a refusal rolls all of it back, so the code, the
      // pending secret and the attempt are none of them wasted (KAN-245).
      confirmed =
          transactions.execute(status -> {
            lockOperator(operatorId);
            if (authenticators.isEnrolled(operatorId)) {
              throw alreadySetUp();
            }
            // Confirming before set-up is a step out of order, not a wrong code, so it is not
            // counted towards the lock.
            if (!authenticators.isEnrolmentStarted(operatorId)) {
              throw notSetUp();
            }
            if (!mayStillSignIn(operatorId)
                || steps.spend(stepId, operatorId, clock.instant()) != 1) {
              return Optional.empty();
            }
            Optional<List<String>> recoveryCodes = authenticators.confirm(operatorId, code);
            if (recoveryCodes.isEmpty()) {
              throw new WrongCode();
            }
            return Optional.of(new ConfirmedSignIn(startSession(operatorId), recoveryCodes.get()));
          });
    } catch (WrongCode e) {
      throw wrongCode("OPERATOR_TOTP_ENROLMENT_FAILED", operator);
    } catch (DomainException e) {
      throw outOfOrder(operatorId, e);
    }
    ConfirmedSignIn started = confirmed.orElseThrow(() -> signInAgain(operatorId));
    auditOperator("OPERATOR_SIGN_IN_SUCCEEDED", Outcome.SUCCESS, operatorId, operatorId);
    auditOperator("OPERATOR_TOTP_ENROLLED", Outcome.SUCCESS, operatorId, operatorId);
    return started;
  }

  /**
   * Checks the authenticator code, the usual second step, and finishes signing in.
   *
   * @param operatorId the operator whose password was right
   * @param stepId the sign-in attempt the token names
   * @param code the code from the app; each code works once
   * @return the session
   * @throws DomainException with {@code INVALID_SECOND_FACTOR_CODE} for a wrong or reused code,
   *     {@code SECOND_FACTOR_NOT_SET_UP} before an authenticator is confirmed, or {@code
   *     INVALID_CREDENTIALS} when the attempt was spent or the operator may no longer sign in
   */
  public SignIn verify(UUID operatorId, UUID stepId, String code) {
    Operator operator = signingIn(operatorId);
    requireUsableStep(operatorId, stepId);
    if (!authenticators.isEnrolled(operatorId)) {
      throw outOfOrder(operatorId, notSetUp());
    }
    Optional<SignIn> signIn;
    try {
      // One transaction, attempt spent before the code is checked: if the attempt expired or a
      // newer sign-in spent it while this one waited, the code is not consumed, and a wrong code
      // rolls the spend back so the operator can try again (KAN-245).
      signIn =
          transactions.execute(status -> {
            lockOperator(operatorId);
            if (!mayStillSignIn(operatorId)
                || !authenticators.isEnrolled(operatorId)
                || steps.spend(stepId, operatorId, clock.instant()) != 1) {
              return Optional.empty();
            }
            if (!authenticators.verify(operatorId, code)) {
              throw new WrongCode();
            }
            return Optional.of(startSession(operatorId));
          });
    } catch (WrongCode e) {
      throw wrongCode("OPERATOR_SECOND_STEP_FAILED", operator);
    }
    SignIn started = signIn.orElseThrow(() -> signInAgain(operatorId));
    auditOperator("OPERATOR_SIGN_IN_SUCCEEDED", Outcome.SUCCESS, operatorId, operatorId);
    return started;
  }

  /**
   * Checks a fresh authenticator code from a signed-in operator, for a sensitive action such as
   * inviting an owner (KAN-242). The session stays as it is; only the new access token shows the
   * fresh code.
   *
   * @param operatorId the signed-in operator
   * @param code the code from the app; each code works once
   * @return an access token that shows the code was just entered
   * @throws DomainException with {@code INVALID_SECOND_FACTOR_CODE} for a wrong or reused code, or
   *     {@code INVALID_CREDENTIALS} when the operator may no longer sign in
   */
  public IssuedAccessToken stepUp(UUID operatorId, String code) {
    Operator operator = signingIn(operatorId);
    if (!authenticators.isEnrolled(operatorId)) {
      throw outOfOrder(operatorId, notSetUp());
    }
    if (!authenticators.verify(operatorId, code)) {
      throw wrongCode("OPERATOR_STEP_UP_FAILED", operator);
    }
    transactions.executeWithoutResult(status -> lockouts.clear(operatorId));
    auditOperator("OPERATOR_STEPPED_UP", Outcome.SUCCESS, operatorId, operatorId);
    return accessTokens.issueForOperator(operatorId, operator.getRole().tokenRoles());
  }

  /**
   * Uses a recovery code in place of the authenticator, for an operator without their device.
   *
   * @param operatorId the operator whose password was right
   * @param stepId the sign-in attempt the token names
   * @param code one of the operator's recovery codes; each works once
   * @return the session and how many recovery codes are left
   * @throws DomainException with {@code INVALID_SECOND_FACTOR_CODE} for a wrong or used code,
   *     {@code SECOND_FACTOR_NOT_SET_UP} before an authenticator is confirmed, or {@code
   *     INVALID_CREDENTIALS} when the attempt was spent or the operator may no longer sign in
   */
  public RecoveredSignIn recover(UUID operatorId, UUID stepId, String code) {
    Operator operator = signingIn(operatorId);
    requireUsableStep(operatorId, stepId);
    if (!authenticators.isEnrolled(operatorId)) {
      throw outOfOrder(operatorId, notSetUp());
    }
    Optional<SignIn> signIn;
    try {
      // One transaction, attempt spent before the recovery code: a refused attempt never burns
      // a recovery code, and a wrong code rolls the spend back (KAN-245).
      signIn =
          transactions.execute(status -> {
            lockOperator(operatorId);
            if (!mayStillSignIn(operatorId)
                || !authenticators.isEnrolled(operatorId)
                || steps.spend(stepId, operatorId, clock.instant()) != 1) {
              return Optional.empty();
            }
            if (!authenticators.useRecoveryCode(operatorId, code)) {
              throw new WrongCode();
            }
            return Optional.of(startSession(operatorId));
          });
    } catch (WrongCode e) {
      throw wrongCode("OPERATOR_RECOVERY_CODE_FAILED", operator);
    }
    SignIn started = signIn.orElseThrow(() -> signInAgain(operatorId));
    auditOperator("OPERATOR_SIGN_IN_SUCCEEDED", Outcome.SUCCESS, operatorId, operatorId);
    auditOperator("OPERATOR_RECOVERY_CODE_USED", Outcome.SUCCESS, operatorId, operatorId);
    return new RecoveredSignIn(started, authenticators.recoveryCodesLeft(operatorId));
  }

  /**
   * Removes another operator's authenticator and recovery codes and ends their sessions, so they
   * set up a new one at their next sign-in. An operator cannot reset their own: someone who knows
   * only the password must not be able to replace the second step.
   *
   * @param actorId the operator doing the reset
   * @param operatorId the operator whose authenticator is reset
   * @throws DomainException with {@code OWN_SECOND_FACTOR_RESET} for the actor's own account, or
   *     {@code NOT_FOUND} for an unknown operator
   */
  public void resetSecondStep(UUID actorId, UUID operatorId) {
    if (actorId.equals(operatorId)) {
      auditOperator("OPERATOR_TOTP_RESET", Outcome.DENIED, actorId, operatorId);
      throw new DomainException(
          IdentityErrorCode.OWN_SECOND_FACTOR_RESET,
          "Another operator has to reset your authenticator.");
    }
    // Under the operator's row lock, like setting up and signing in, so a reset never lands in the
    // middle of a confirmation or a sign-in that is finishing.
    transactions.executeWithoutResult(status -> {
      if (operators.findLockedById(operatorId).isEmpty()) {
        throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such operator.");
      }
      authenticators.reset(operatorId);
      sessions.endAllSessions(operatorId);
    });
    auditOperator("OPERATOR_TOTP_RESET", Outcome.SUCCESS, actorId, operatorId);
  }

  /**
   * Exchanges a refresh token for a new pair, while the operator may still sign in.
   *
   * @param refreshToken the token from the cookie, or {@code null}
   * @return the new access token and refresh token
   * @throws DomainException with {@code INVALID_REFRESH_TOKEN} when the token is missing, unknown,
   *     expired, revoked or reused, the operator was disabled or locked, or the session did not
   *     pass the authenticator app step
   */
  public SignIn refresh(String refreshToken) {
    if (refreshToken == null || refreshToken.isBlank()) {
      throw invalidRefreshToken();
    }
    // A token written by code from before the authenticator step (a rolling deploy or a rollback)
    // never refreshes into a token that claims both steps (KAN-244).
    Optional<UUID> unmarked = sessions.operatorWithoutSecondStep(refreshToken);
    if (unmarked.isPresent()) {
      sessions.endSession(refreshToken);
      throw refusedRefresh("OPERATOR_REFRESH_WITHOUT_SECOND_STEP", unmarked.get());
    }
    RefreshTokens.Rotation rotation =
        sessions.rotate(refreshToken).orElseThrow(OperatorSignInService::invalidRefreshToken);
    Optional<UserDetails> account =
        accounts
            .loadById(rotation.subjectId())
            .filter(UserDetails::isEnabled)
            .filter(UserDetails::isAccountNonLocked);
    if (account.isEmpty()) {
      sessions.endSession(rotation.familyId());
      throw invalidRefreshToken();
    }
    // An operator without a confirmed authenticator, such as one reset while the reset's own end
    // of their sessions was still on its way, never refreshes into a token that claims both steps.
    if (!authenticators.isEnrolled(rotation.subjectId())) {
      sessions.endSession(rotation.familyId());
      throw refusedRefresh("OPERATOR_REFRESH_WITHOUT_AUTHENTICATOR", rotation.subjectId());
    }
    // The roles are read again, so a changed role applies at the next refresh, and the token
    // keeps the time the session's code was entered, so a refresh never counts as a fresh code.
    return new SignIn(
        accessTokens.issueForOperator(
            rotation.subjectId(),
            roles(account.get()),
            sessions.startedAt(rotation.familyId()).orElseThrow()),
        rotation.next());
  }

  /**
   * Ends the session a refresh token belongs to; a missing or unknown token is ignored.
   *
   * @param refreshToken the token from the cookie, or {@code null}
   */
  public void signOut(String refreshToken) {
    if (refreshToken != null && !refreshToken.isBlank()) {
      sessions.endSession(refreshToken);
    }
  }

  /**
   * A fresh password-step token for one new attempt, spending every earlier attempt of the operator
   * so only the newest sign-in can finish (KAN-245). The operator's row is locked first, so two
   * sign-ins at once run one after the other and the second spends the first's attempt instead of
   * both staying usable.
   */
  private IssuedAccessToken newPasswordStepToken(UUID operatorId) {
    return transactions.execute(status -> {
      lockOperator(operatorId);
      steps.spendAllForOperator(operatorId, clock.instant());
      OperatorPasswordStep step =
          steps.saveAndFlush(
              new OperatorPasswordStep(
                  operatorId,
                  clock.instant().plus(accessTokenProperties.operatorPasswordStepTimeToLive())));
      return accessTokens.issueForOperatorPasswordStep(operatorId, step.getId());
    });
  }

  /** Refuses a spent, expired or another operator's password-step token (KAN-245). */
  private void requireUsableStep(UUID operatorId, UUID stepId) {
    if (!steps.isUsable(stepId, operatorId, clock.instant())) {
      throw signInAgain(operatorId);
    }
  }

  private void countFailure(String email) {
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

  /**
   * The operator in the middle of signing in, while they still may: not disabled, and not locked by
   * wrong passwords or codes since the password step.
   */
  private Operator signingIn(UUID operatorId) {
    Optional<Operator> operator =
        mayStillSignIn(operatorId) ? operators.findById(operatorId) : Optional.empty();
    return operator.orElseThrow(() -> signInAgain(operatorId));
  }

  private boolean mayStillSignIn(UUID operatorId) {
    return accounts
        .loadById(operatorId)
        .filter(UserDetails::isEnabled)
        .filter(UserDetails::isAccountNonLocked)
        .isPresent();
  }

  private DomainException signInAgain(UUID operatorId) {
    auditOperator("OPERATOR_SECOND_STEP_REFUSED", Outcome.DENIED, operatorId, operatorId);
    return new DomainException(IdentityErrorCode.INVALID_CREDENTIALS, "Sign in again to continue.");
  }

  /**
   * Locks the operator's row until the transaction ends, so setting up, confirming, resetting and
   * finishing a sign-in run one after the other: two set-up requests at once cannot both add an
   * authenticator, and none of them can land between another's check and its write.
   */
  private void lockOperator(UUID operatorId) {
    operators.findLockedById(operatorId);
  }

  /**
   * Starts the session at the end of a sign-in whose attempt was spent and whose code was accepted,
   * in the same transaction and under the operator's row lock: a reset or a disable that committed
   * first stops the sign-in, and one that comes later waits for the session and then ends it.
   */
  private SignIn startSession(UUID operatorId) {
    lockouts.clear(operatorId);
    Operator operator =
        operators
            .findById(operatorId)
            .orElseThrow(() ->
                new DomainException(
                    IdentityErrorCode.INVALID_CREDENTIALS, "Sign in again to continue."));
    operator.signedIn(clock.instant());
    return new SignIn(
        accessTokens.issueForOperator(operatorId, operator.getRole().tokenRoles()),
        sessions.startSession(operatorId));
  }

  /**
   * Rolls back the transaction finishing a sign-in when the code was wrong, so the attempt is not
   * spent and the operator can try again until the lockout or the expiry. The failure itself is
   * counted and audited after the rollback.
   */
  private static final class WrongCode extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private WrongCode() {
      super(null, null, false, false);
    }
  }

  private DomainException wrongCode(String action, Operator operator) {
    countFailure(operator.getEmail());
    auditOperator(action, Outcome.FAILURE, operator.getId(), operator.getId());
    return new DomainException(
        IdentityErrorCode.INVALID_SECOND_FACTOR_CODE, "The code is incorrect or was used already.");
  }

  /**
   * Records a second step taken out of order, such as a code before set-up, in the platform audit
   * log. It runs after the transaction that refused the step has rolled back, so the entry stays.
   */
  private DomainException outOfOrder(UUID operatorId, DomainException refusal) {
    String action =
        refusal.code() == IdentityErrorCode.SECOND_FACTOR_ALREADY_SET_UP
            ? "OPERATOR_SECOND_FACTOR_ALREADY_SET_UP"
            : "OPERATOR_SECOND_FACTOR_NOT_SET_UP";
    auditOperator(action, Outcome.DENIED, operatorId, operatorId);
    return refusal;
  }

  private static DomainException alreadySetUp() {
    return new DomainException(
        IdentityErrorCode.SECOND_FACTOR_ALREADY_SET_UP,
        "An authenticator is already set up; enter its code instead.");
  }

  private static DomainException notSetUp() {
    return new DomainException(
        IdentityErrorCode.SECOND_FACTOR_NOT_SET_UP, "Set up an authenticator app first.");
  }

  /** The roles an operator's token carries, read from their account. */
  private static List<String> roles(UserDetails account) {
    return account.getAuthorities().stream()
        .map(GrantedAuthority::getAuthority)
        .map(authority -> authority.substring(ROLE_PREFIX.length()))
        .toList();
  }

  private void auditOperator(String action, Outcome outcome, UUID actorId, UUID operatorId) {
    audit(action, outcome, "operator", operatorId.toString(), actorId);
  }

  private DomainException refused(String action, String email) {
    audit(action, Outcome.FAILURE, "email", email, null);
    return new DomainException(
        IdentityErrorCode.INVALID_CREDENTIALS, "The email or password is incorrect.");
  }

  private void audit(
      String action, Outcome outcome, String targetType, String targetId, UUID operatorId) {
    events.publishEvent(
        new OperatorAuditEvent(
            new AuditEvent(action, outcome, operatorId, targetType, targetId), operatorId));
  }

  /** Refuses a refresh for a missing second step, recording why in the platform audit log. */
  private DomainException refusedRefresh(String action, UUID operatorId) {
    auditOperator(action, Outcome.DENIED, operatorId, operatorId);
    return invalidRefreshToken();
  }

  private static DomainException invalidRefreshToken() {
    return new DomainException(
        IdentityErrorCode.INVALID_REFRESH_TOKEN, "Sign in again to continue.");
  }

  /** What an operator does after a right password. */
  public enum NextStep {
    /** Set up an authenticator app; the operator has none yet. */
    SET_UP_AUTHENTICATOR,
    /** Enter the code from the authenticator app, or a recovery code. */
    ENTER_CODE
  }

  /**
   * The answer to a right password.
   *
   * @param accessToken the token for the second step only
   * @param nextStep what the operator does next
   */
  public record PasswordStep(IssuedAccessToken accessToken, NextStep nextStep) {}

  /**
   * A started enrolment and the fresh password-step token for its confirmation.
   *
   * @param enrolment the secret, its otpauth link and the link as a QR code
   * @param accessToken the fresh password-step token; the presented one was spent
   * @param restarted true when a pending secret was replaced
   */
  public record EnrolmentStep(
      Enrolment enrolment, IssuedAccessToken accessToken, boolean restarted) {}

  /**
   * A sign-in finished by confirming a new authenticator.
   *
   * @param signIn the session
   * @param recoveryCodes the new recovery codes, shown only now
   */
  public record ConfirmedSignIn(SignIn signIn, List<String> recoveryCodes) {

    /**
     * Copies the codes.
     *
     * @param signIn the session
     * @param recoveryCodes the codes
     */
    public ConfirmedSignIn {
      recoveryCodes = List.copyOf(recoveryCodes);
    }

    @Override
    public String toString() {
      return "ConfirmedSignIn[recoveryCodes=hidden]";
    }
  }

  /**
   * A sign-in finished with a recovery code.
   *
   * @param signIn the session
   * @param recoveryCodesLeft how many unused recovery codes remain
   */
  public record RecoveredSignIn(SignIn signIn, int recoveryCodesLeft) {}
}

package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.application.OperatorAuthenticators.StartedEnrolment;
import dev.manish.dishpatch.identity.application.SignInService.SignIn;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorPasswordStep;
import dev.manish.dishpatch.identity.domain.OperatorSignedOut;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.OperatorLockouts;
import dev.manish.dishpatch.identity.infrastructure.OperatorPasswordStepRepository;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.AccessTokenProperties;
import dev.manish.dishpatch.shared.security.AuditEvent.Outcome;
import dev.manish.dishpatch.shared.security.IssuedAccessToken;
import java.time.Clock;
import java.time.Duration;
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
  private final OperatorFailures failures;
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
    this.failures = new OperatorFailures(lockouts, properties, events, transactions, clock);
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
        newPasswordStepToken(operatorId, accessTokenProperties.operatorPasswordStepTimeToLive()),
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
      EnrolmentStep outcome =
          transactions.execute(status -> {
            lockOperator(operatorId);
            if (authenticators.isEnrolled(operatorId)) {
              throw alreadySetUp();
            }
            StartedEnrolment enrolment = authenticators.start(operatorId, operator.getEmail());
            if (steps.spend(stepId, operatorId, clock.instant()) != 1) {
              throw new DomainException(
                  IdentityErrorCode.INVALID_CREDENTIALS, "Sign in again to continue.");
            }
            return new EnrolmentStep(
                enrolment.enrolment(),
                // The confirmation can come as long as the new secret is pending, so the token
                // for it lasts as long; a slower operator does not burn a restart (KAN-246).
                newPasswordStepToken(operatorId, OperatorAuthenticators.PENDING_TIME_TO_LIVE),
                enrolment.restarted());
          });
      auditOperator(
          outcome.restarted()
              ? "OPERATOR_TOTP_ENROLMENT_RESTARTED"
              : "OPERATOR_TOTP_ENROLMENT_STARTED",
          Outcome.SUCCESS,
          operatorId,
          operatorId);
      return outcome;
    } catch (DomainException e) {
      if (e.code() == IdentityErrorCode.ENROLMENT_RESTART_LIMITED) {
        auditOperator(
            "OPERATOR_TOTP_ENROLMENT_RESTART_LIMITED", Outcome.DENIED, operatorId, operatorId);
        throw e;
      }
      throw refusal(operatorId, e);
    }
  }

  /**
   * Confirms a new authenticator with its first code and finishes signing in. Confirming, issuing
   * the recovery codes and starting the session are one transaction (KAN-247): if finishing is
   * refused, the enrolment is not confirmed and no unseen recovery codes are lost.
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
            Optional<List<String>> codes = authenticators.confirm(operatorId, code);
            if (codes.isEmpty()) {
              return Optional.empty();
            }
            return Optional.of(
                new ConfirmedSignIn(completeWithin(operatorId, stepId), codes.get()));
          });
    } catch (DomainException e) {
      throw refusal(operatorId, e);
    }
    if (confirmed.isEmpty()) {
      throw wrongCode("OPERATOR_TOTP_ENROLMENT_FAILED", operator);
    }
    auditOperator("OPERATOR_TOTP_ENROLLED", Outcome.SUCCESS, operatorId, operatorId);
    auditOperator("OPERATOR_SIGN_IN_SUCCEEDED", Outcome.SUCCESS, operatorId, operatorId);
    return confirmed.get();
  }

  /**
   * Checks the authenticator code, the usual second step, and finishes signing in. Spending the
   * code and starting the session are one transaction (KAN-247), so a refused finish does not burn
   * the code.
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
    Optional<SignIn> signIn;
    try {
      signIn =
          transactions.execute(status -> {
            lockOperator(operatorId);
            if (!authenticators.isEnrolled(operatorId)) {
              throw notSetUp();
            }
            if (!authenticators.verify(operatorId, code)) {
              return Optional.empty();
            }
            return Optional.of(completeWithin(operatorId, stepId));
          });
    } catch (DomainException e) {
      throw refusal(operatorId, e);
    }
    if (signIn.isEmpty()) {
      throw wrongCode("OPERATOR_SECOND_STEP_FAILED", operator);
    }
    auditOperator("OPERATOR_SIGN_IN_SUCCEEDED", Outcome.SUCCESS, operatorId, operatorId);
    return signIn.get();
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
    Operator operator = checkFreshCode(operatorId, code);
    return accessTokens.issueForOperator(
        operatorId, operator.getRole().tokenRoles(), operator.getTokenVersion());
  }

  /**
   * Checks a fresh authenticator code from a signed-in operator, wherever they work (KAN-349). A
   * wrong one counts towards the lock and is audited like any other.
   *
   * @param operatorId the signed-in operator
   * @param code the code from the app; each code works once
   * @return the operator
   * @throws DomainException with {@code INVALID_SECOND_FACTOR_CODE} for a wrong or reused code, or
   *     {@code INVALID_CREDENTIALS} when the operator may no longer sign in
   */
  Operator checkFreshCode(UUID operatorId, String code) {
    Operator operator = signingIn(operatorId);
    if (!authenticators.isEnrolled(operatorId)) {
      throw outOfOrder(operatorId, notSetUp());
    }
    if (!authenticators.verify(operatorId, code)) {
      throw wrongCode("OPERATOR_STEP_UP_FAILED", operator);
    }
    transactions.executeWithoutResult(status -> lockouts.clear(operatorId));
    auditOperator("OPERATOR_STEPPED_UP", Outcome.SUCCESS, operatorId, operatorId);
    return operator;
  }

  /**
   * Uses a recovery code in place of the authenticator, for an operator without their device.
   * Spending the code and starting the session are one transaction (KAN-247), so a refused finish
   * does not burn the code, and the success audit entry is written only after both commit.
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
    Optional<RecoveredSignIn> recovered;
    try {
      recovered =
          transactions.execute(status -> {
            lockOperator(operatorId);
            if (!authenticators.isEnrolled(operatorId)) {
              throw notSetUp();
            }
            if (!authenticators.useRecoveryCode(operatorId, code)) {
              return Optional.empty();
            }
            SignIn signIn = completeWithin(operatorId, stepId);
            return Optional.of(
                new RecoveredSignIn(signIn, authenticators.recoveryCodesLeft(operatorId)));
          });
    } catch (DomainException e) {
      throw refusal(operatorId, e);
    }
    if (recovered.isEmpty()) {
      throw wrongCode("OPERATOR_RECOVERY_CODE_FAILED", operator);
    }
    auditOperator("OPERATOR_RECOVERY_CODE_USED", Outcome.SUCCESS, operatorId, operatorId);
    auditOperator("OPERATOR_SIGN_IN_SUCCEEDED", Outcome.SUCCESS, operatorId, operatorId);
    return recovered.get();
  }

  /**
   * Removes another operator's authenticator and recovery codes and ends their sessions, so they
   * set up a new one at their next sign-in. An operator cannot reset their own: someone who knows
   * only the password must not be able to replace the second step.
   *
   * @param actorId the operator doing the reset
   * @param operatorId the operator whose authenticator is reset
   * @throws DomainException with {@code OPERATOR_SELF_ACTION_NOT_ALLOWED} for the actor's own
   *     account, or {@code NOT_FOUND} for an unknown operator
   */
  public void resetSecondStep(UUID actorId, UUID operatorId) {
    if (actorId.equals(operatorId)) {
      auditOperator("OPERATOR_TOTP_RESET", Outcome.DENIED, actorId, operatorId);
      throw new DomainException(
          IdentityErrorCode.OPERATOR_SELF_ACTION_NOT_ALLOWED,
          "Another operator has to reset your authenticator.");
    }
    // Under the operator's row lock, like setting up and signing in, so a reset never lands in the
    // middle of a confirmation or a sign-in that is finishing.
    transactions.executeWithoutResult(status -> {
      Operator target =
          operators
              .findLockedById(operatorId)
              .orElseThrow(
                  () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such operator."));
      target.revokeAccessTokens();
      authenticators.reset(operatorId);
      sessions.endAllSessions(operatorId);
      // A sign-in already past its password could otherwise set up a new authenticator with the
      // attempt it holds; after a reset, set-up starts from a fresh sign-in only.
      steps.spendAllForOperator(operatorId, clock.instant());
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
            sessions.startedAt(rotation.familyId()).orElseThrow(),
            tokenVersion(rotation.subjectId())),
        rotation.next(),
        false);
  }

  /**
   * Ends the session a refresh token belongs to, and the operator's work inside restaurants
   * (KAN-349); a missing or unknown token is ignored.
   *
   * @param refreshToken the token from the cookie, or {@code null}
   */
  public void signOut(String refreshToken) {
    if (refreshToken != null && !refreshToken.isBlank()) {
      Optional<UUID> operator = sessions.operatorOf(refreshToken);
      sessions.endSession(refreshToken);
      operator.map(OperatorSignedOut::new).ifPresent(events::publishEvent);
    }
  }

  /**
   * A fresh password-step token for one new attempt, spending every earlier attempt of the operator
   * so only the newest sign-in can finish (KAN-245).
   */
  private IssuedAccessToken newPasswordStepToken(UUID operatorId, Duration timeToLive) {
    return transactions.execute(status -> {
      // Under the operator's row lock, so of two sign-ins at once only the later attempt stays
      // usable: each spends the earlier attempts before adding its own.
      lockOperator(operatorId);
      steps.spendAllForOperator(operatorId, clock.instant());
      OperatorPasswordStep step =
          steps.saveAndFlush(
              new OperatorPasswordStep(operatorId, clock.instant().plus(timeToLive)));
      return accessTokens.issueForOperatorPasswordStep(operatorId, step.getId(), timeToLive);
    });
  }

  /** Refuses a spent, expired or another operator's password-step token (KAN-245). */
  private void requireUsableStep(UUID operatorId, UUID stepId) {
    if (!steps.isUsable(stepId, operatorId, clock.instant())) {
      throw signInAgain(operatorId);
    }
  }

  private void countFailure(String email) {
    failures.countFailure(email);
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
   * Finishes signing in inside the caller's transaction, which already holds the operator's row
   * lock: clears the lockout count and starts the session. The operator is checked again under the
   * lock, so a reset or a disable that committed after the password step stops the sign-in;
   * refusing here rolls the whole transaction back, so the code that was just spent is not burned
   * (KAN-247). The success audit entry is the caller's, after the transaction commits.
   */
  private SignIn completeWithin(UUID operatorId, UUID stepId) {
    // Spending the attempt is part of finishing: a token that was already spent, expired or
    // issued to another operator gets no session, however good the code was (KAN-245). A refusal
    // rolls back the code or enrolment spent in the same transaction (KAN-247).
    if (!mayStillSignIn(operatorId)
        || !authenticators.isEnrolled(operatorId)
        || steps.spend(stepId, operatorId, clock.instant()) != 1) {
      throw new DomainException(
          IdentityErrorCode.INVALID_CREDENTIALS, "Sign in again to continue.");
    }
    lockouts.clear(operatorId);
    Operator operator = operators.findById(operatorId).orElseThrow();
    operator.signedIn(clock.instant());
    return new SignIn(
        accessTokens.issueForOperator(
            operatorId, operator.getRole().tokenRoles(), operator.getTokenVersion()),
        sessions.startSession(operatorId),
        false);
  }

  /**
   * The refusal to answer with after a second-step transaction rolled back: an out-of-order step is
   * audited as such, and a refused finish is audited as a refused second step. Neither counts
   * towards the lock; wrong codes do, through {@link #wrongCode}.
   */
  private DomainException refusal(UUID operatorId, DomainException refusal) {
    if (refusal.code() == IdentityErrorCode.INVALID_CREDENTIALS) {
      return signInAgain(operatorId);
    }
    return outOfOrder(operatorId, refusal);
  }

  private long tokenVersion(UUID operatorId) {
    return operators.findById(operatorId).map(Operator::getTokenVersion).orElseThrow();
  }

  private DomainException wrongCode(String action, Operator operator) {
    return failures.wrongCode(action, operator);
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
    failures.auditOperator(action, outcome, actorId, operatorId);
  }

  private DomainException refused(String action, String email) {
    audit(action, Outcome.FAILURE, "email", email, null);
    return new DomainException(
        IdentityErrorCode.INVALID_CREDENTIALS, "The email or password is incorrect.");
  }

  private void audit(
      String action, Outcome outcome, String targetType, String targetId, UUID operatorId) {
    failures.audit(action, outcome, targetType, targetId, operatorId);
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
      AuthenticatorEnrolment enrolment, IssuedAccessToken accessToken, boolean restarted) {}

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

package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.application.SignInService.SignIn;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.OperatorAuditEvent;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.OperatorLockouts;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.AuditEvent.Outcome;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Platform operators sign in, refresh and sign out (KAN-155). The password check is Spring
 * Security's, on its own authentication manager over the operator table; tokens are signed with the
 * operators' own keys and audience, so they are never accepted on tenant routes. Every sign-in and
 * every refusal goes to the platform audit log.
 */
public class OperatorSignInService {

  private static final List<String> ROLES = List.of(OperatorRole.OPERATOR.name());

  private final AuthenticationManager authenticationManager;
  private final OperatorAccounts accounts;
  private final OperatorRepository operators;
  private final OperatorLockouts lockouts;
  private final SignInProperties.Lockout lockout;
  private final AccessTokenIssuer accessTokens;
  private final OperatorRefreshTokens sessions;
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
    this.events = events;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * Checks an operator's email and password and starts a session.
   *
   * @param email the email, in any case
   * @param password the password
   * @return the access token and the refresh token for the cookie
   * @throws DomainException with {@code INVALID_CREDENTIALS} for a wrong email or password, or a
   *     locked or disabled account; the answer is the same for each so it reveals nothing
   */
  public SignIn signIn(String email, String password) {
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
      countWrongPassword(normalized);
      throw refused("OPERATOR_SIGN_IN_FAILED", normalized);
    }
    transactions.executeWithoutResult(status -> {
      lockouts.clear(operatorId);
      operators.findById(operatorId).ifPresent(operator -> operator.signedIn(clock.instant()));
    });
    audit(
        "OPERATOR_SIGN_IN_SUCCEEDED",
        Outcome.SUCCESS,
        "operator",
        operatorId.toString(),
        operatorId);
    return new SignIn(
        accessTokens.issueForOperator(operatorId, ROLES), sessions.startSession(operatorId));
  }

  /**
   * Exchanges a refresh token for a new pair, while the operator may still sign in.
   *
   * @param refreshToken the token from the cookie, or {@code null}
   * @return the new access token and refresh token
   * @throws DomainException with {@code INVALID_REFRESH_TOKEN} when the token is missing, unknown,
   *     expired, revoked or reused, or the operator was disabled or locked
   */
  public SignIn refresh(String refreshToken) {
    if (refreshToken == null || refreshToken.isBlank()) {
      throw invalidRefreshToken();
    }
    RefreshTokens.Rotation rotation =
        sessions.rotate(refreshToken).orElseThrow(OperatorSignInService::invalidRefreshToken);
    boolean allowed =
        accounts
            .loadById(rotation.subjectId())
            .filter(UserDetails::isEnabled)
            .filter(UserDetails::isAccountNonLocked)
            .isPresent();
    if (!allowed) {
      sessions.endSession(rotation.familyId());
      throw invalidRefreshToken();
    }
    return new SignIn(accessTokens.issueForOperator(rotation.subjectId(), ROLES), rotation.next());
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

  private void countWrongPassword(String email) {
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

  private DomainException refused(String action, String email) {
    audit(action, Outcome.FAILURE, "email", email.isEmpty() ? "-" : email, null);
    return new DomainException(
        IdentityErrorCode.INVALID_CREDENTIALS, "The email or password is incorrect.");
  }

  private void audit(
      String action, Outcome outcome, String targetType, String targetId, UUID operatorId) {
    events.publishEvent(
        new OperatorAuditEvent(
            new AuditEvent(action, outcome, operatorId, targetType, targetId), operatorId));
  }

  private static DomainException invalidRefreshToken() {
    return new DomainException(
        IdentityErrorCode.INVALID_REFRESH_TOKEN, "Sign in again to continue.");
  }
}

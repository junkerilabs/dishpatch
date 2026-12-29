package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.IssuedAccessToken;
import dev.manish.dishpatch.shared.security.TokenAudience;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Customer sign-up and sign-in for the request's tenant. Staff accounts are invited, not
 * registered.
 *
 * <p>Neither use case tells a caller whether an email has an account: sign-up answers the same way
 * for a taken email, and every failed sign-in gets the same refusal. Spring Security's
 * authentication manager runs the password check, including a dummy check for unknown emails so
 * both take the same time.
 */
public class SignInService {

  private static final String EMAIL_CONSTRAINT = "uq_users_tenant_id_email";

  private final UserRepository users;
  private final SignInAccounts accounts;
  private final PasswordPolicy passwordPolicy;
  private final PasswordEncoder passwordEncoder;
  private final AuthenticationManager authenticationManager;
  private final AccessTokenIssuer accessTokens;
  private final RefreshTokens refreshTokens;
  private final EmailVerifications verifications;
  private final StaffAuthenticators authenticators;
  private final Passkeys passkeys;
  private final TransactionOperations transactions;

  /**
   * Sign-up and sign-in.
   *
   * @param users the user table
   * @param accounts loads the account a refresh belongs to
   * @param passwordPolicy the rules a new password must meet
   * @param passwordEncoder hashes new passwords
   * @param authenticationManager checks a sign-in's password and lockout
   * @param accessTokens issues the access token
   * @param refreshTokens starts, refreshes and ends sessions
   * @param verifications sends the verification link, or the notice to an existing account
   * @param authenticators the staff's second sign-in step
   * @param passkeys checks a sign-in with a passkey
   * @param transactions runs a sign-up, and runs it again after losing a race for the address
   */
  @SuppressWarnings("java:S107") // Each collaborator is a separate concern of sign-up and sign-in.
  public SignInService(
      UserRepository users,
      SignInAccounts accounts,
      PasswordPolicy passwordPolicy,
      PasswordEncoder passwordEncoder,
      AuthenticationManager authenticationManager,
      AccessTokenIssuer accessTokens,
      RefreshTokens refreshTokens,
      EmailVerifications verifications,
      StaffAuthenticators authenticators,
      Passkeys passkeys,
      TransactionOperations transactions) {
    this.users = users;
    this.accounts = accounts;
    this.passwordPolicy = passwordPolicy;
    this.passwordEncoder = passwordEncoder;
    this.authenticationManager = authenticationManager;
    this.accessTokens = accessTokens;
    this.refreshTokens = refreshTokens;
    this.verifications = verifications;
    this.authenticators = authenticators;
    this.passkeys = passkeys;
    this.transactions = transactions;
  }

  /**
   * Creates a customer account in the request's tenant and emails it a link to confirm the address
   * (KAN-241). A taken email changes nothing and looks the same to the caller; only the account's
   * owner is told, by email, that someone tried. The password is checked and hashed either way, so
   * the two cases take the same time. When two sign-ups for one address arrive together, the
   * database lets one win; the other runs again, finds the account and gets the same answer.
   *
   * @param email the email to sign in with
   * @param password the chosen password
   * @param name the name people read
   * @throws DomainException when the password breaks the policy
   */
  public void register(String email, String password, String name) {
    passwordPolicy.check(password);
    String hash = passwordEncoder.encode(password);
    try {
      transactions.executeWithoutResult(status -> signUp(email, hash, name));
    } catch (DataIntegrityViolationException e) {
      if (!UniqueConstraints.violates(e, EMAIL_CONSTRAINT)) {
        throw e;
      }
      transactions.executeWithoutResult(status -> signUp(email, hash, name));
    }
  }

  private void signUp(String email, String hash, String name) {
    String normalized = User.normalizeEmail(email);
    Optional<User> existing = users.findByEmail(normalized);
    if (existing.isPresent()) {
      verifications.signUpAttempted(existing.get());
      return;
    }
    verifications.signedUp(
        users.saveAndFlush(new User(normalized, hash, name.strip(), Role.CUSTOMER)));
  }

  /**
   * Signs a user in to the request's tenant. Not one transaction: a wrong password must be counted
   * even though the sign-in fails.
   *
   * @param email the email
   * @param password the password
   * @param code the authenticator app's code or a recovery code, or {@code null} for none
   * @param kind where the person signs in
   * @return the access token and the refresh token
   * @throws DomainException with {@link IdentityErrorCode#INVALID_CREDENTIALS} for an unknown
   *     email, a wrong password, or a locked or disabled account alike; once the password is right,
   *     with {@link IdentityErrorCode#SECOND_FACTOR_REQUIRED} or {@link
   *     IdentityErrorCode#INVALID_SECOND_FACTOR_CODE} for an account with a second step (KAN-182)
   */
  public SignIn signIn(String email, String password, String code, SessionKind kind) {
    SignInUser user;
    try {
      user =
          (SignInUser)
              authenticationManager
                  .authenticate(SecondFactorAuthenticationProvider.attempt(email, password, code))
                  .getPrincipal();
    } catch (SecondFactorAuthenticationProvider.CodeMissingException e) {
      throw new DomainException(
          IdentityErrorCode.SECOND_FACTOR_REQUIRED,
          "Enter the code from your authenticator app, or a recovery code.");
    } catch (SecondFactorAuthenticationProvider.CodeWrongException e) {
      throw new DomainException(
          IdentityErrorCode.INVALID_SECOND_FACTOR_CODE,
          "The code is incorrect or was already used.");
    } catch (AuthenticationException e) {
      throw new DomainException(
          IdentityErrorCode.INVALID_CREDENTIALS, "The email or password is incorrect.");
    }
    return startSession(user, kind);
  }

  /**
   * Signs a user in to the request's tenant with a passkey (KAN-190). The device checked the person
   * itself, so no authenticator code is asked for, and a lock after someone else's wrong passwords
   * does not stop the owner of the passkey.
   *
   * @param attemptId the attempt the browser answers
   * @param credential the browser's answer
   * @param kind where the person signs in
   * @return the access token and the refresh token
   * @throws DomainException with {@link IdentityErrorCode#PASSKEY_REFUSED}, also for a disabled
   *     account
   */
  public SignIn signInWithPasskey(
      UUID attemptId, Map<String, Object> credential, SessionKind kind) {
    return accounts
        .loadById(passkeys.verifySignIn(attemptId, credential, kind))
        .filter(SignInUser::isEnabled)
        .map(user -> startSession(user, kind))
        .orElseThrow(() ->
            new DomainException(
                IdentityErrorCode.PASSKEY_REFUSED, "The passkey was not accepted. Try again."));
  }

  /**
   * Exchanges a refresh token for a new access token and a new refresh token. The roles in the new
   * access token are read again, so a role change shows up at the next refresh. Not one
   * transaction: a reused token must stay revoked even though the refresh fails.
   *
   * @param refreshToken the refresh token, or {@code null} when the request had none
   * @param kind where the session lives; a token of the other kind is refused
   * @return the new access token and the next refresh token
   * @throws DomainException with {@link IdentityErrorCode#INVALID_REFRESH_TOKEN} when there is no
   *     valid session, including when the account was disabled or removed
   */
  public SignIn refresh(String refreshToken, SessionKind kind) {
    if (refreshToken == null || refreshToken.isBlank()) {
      throw invalidRefreshToken();
    }
    RefreshTokens.Rotation rotation =
        refreshTokens.rotate(refreshToken, kind).orElseThrow(SignInService::invalidRefreshToken);
    Optional<SignInUser> user =
        accounts.loadById(rotation.subjectId()).filter(SignInUser::isEnabled);
    if (user.isEmpty()) {
      refreshTokens.endSession(rotation.familyId());
      throw invalidRefreshToken();
    }
    return issue(user.get(), rotation.next());
  }

  /**
   * Ends the session a refresh token belongs to. A missing or unknown token changes nothing, so
   * logout always succeeds.
   *
   * @param refreshToken the refresh token, or {@code null} when the request had none
   * @param kind where the session lives
   */
  public void signOut(String refreshToken, SessionKind kind) {
    if (refreshToken != null && !refreshToken.isBlank()) {
      refreshTokens.endSession(refreshToken, kind);
    }
  }

  /**
   * Changes the signed-in user's password. Every session of the user ends, this one included, and a
   * new session is started for the caller, so only the device that made the change stays signed in.
   * The user is told by email.
   *
   * @param userId the signed-in user
   * @param currentPassword the password the user signs in with now
   * @param newPassword the chosen password
   * @return a new access token and refresh token for the caller
   * @throws DomainException with {@link IdentityErrorCode#CURRENT_PASSWORD_INCORRECT}, a password
   *     policy code, or {@link IdentityErrorCode#INVALID_CREDENTIALS} when the account is gone or
   *     disabled
   */
  @Transactional
  public SignIn changePassword(UUID userId, String currentPassword, String newPassword) {
    User user = users.findById(userId).orElseThrow(SignInService::accountUnavailable);
    if (!passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
      throw new DomainException(
          IdentityErrorCode.CURRENT_PASSWORD_INCORRECT, "The current password is incorrect.");
    }
    passwordPolicy.check(newPassword);
    user.changePassword(passwordEncoder.encode(newPassword));
    users.save(user);
    return startSession(activeAccount(userId), SessionKind.BROWSER);
  }

  /**
   * Turns on the signed-in user's second step with their new authenticator app's first code
   * (KAN-182). Every session of the user ends, this one included, and a new one is started for the
   * caller, so a session someone else held does not outlive the change.
   *
   * @param userId the signed-in user
   * @param code the code from the app
   * @return a new access token and refresh token, and the recovery codes, shown only now
   * @throws DomainException with {@link IdentityErrorCode#INVALID_SECOND_FACTOR_CODE} or {@link
   *     IdentityErrorCode#SECOND_FACTOR_NOT_SET_UP}
   */
  @Transactional
  public SecondFactorOn turnOnSecondFactor(UUID userId, String code) {
    List<String> recoveryCodes = authenticators.confirm(userId, code);
    signOutEverywhere(userId);
    return new SecondFactorOn(
        startSession(activeAccount(userId), SessionKind.BROWSER), recoveryCodes);
  }

  private SignInUser activeAccount(UUID userId) {
    return accounts
        .loadById(userId)
        .filter(SignInUser::isEnabled)
        .orElseThrow(SignInService::accountUnavailable);
  }

  /**
   * Ends every session of a user on every device, and refuses the access tokens already issued, so
   * a stolen one stops working at once rather than at its expiry (KAN-249).
   *
   * @param userId the signed-in user
   */
  @Transactional
  public void signOutEverywhere(UUID userId) {
    users.findById(userId).ifPresent(User::revokeAccessTokens);
    refreshTokens.endAllSessions(userId);
  }

  private SignIn startSession(SignInUser user, SessionKind kind) {
    return issue(user, refreshTokens.startSession(user, kind));
  }

  /**
   * Issues an access token for the user's tenant, with the audience their roles call for. Someone
   * who still has to set up the second step their restaurant requires gets a token without roles:
   * it opens their own account, where they set it up, and nothing of the restaurant's (KAN-182).
   *
   * @param user the signed-in user
   * @param refreshToken the session's refresh token
   * @return both tokens
   */
  private SignIn issue(SignInUser user, RefreshTokens.IssuedRefreshToken refreshToken) {
    TokenAudience audience = user.isStaff() ? TokenAudience.STAFF : TokenAudience.CUSTOMER;
    boolean setupRequired = authenticators.setupRequired(user);
    IssuedAccessToken accessToken =
        accessTokens.issueForTenant(
            audience,
            user.getId(),
            user.getTenantId(),
            setupRequired ? List.of() : user.roleNames(),
            user.isEmailVerified(),
            user.getTokenVersion());
    return new SignIn(accessToken, refreshToken, setupRequired);
  }

  /**
   * The refusal for a signed-in caller whose account is gone or disabled.
   *
   * @return the exception to throw
   */
  private static DomainException accountUnavailable() {
    return new DomainException(IdentityErrorCode.INVALID_CREDENTIALS, "Sign in again to continue.");
  }

  /**
   * The refusal for a refresh without a valid session.
   *
   * @return the exception to throw
   */
  private static DomainException invalidRefreshToken() {
    return new DomainException(
        IdentityErrorCode.INVALID_REFRESH_TOKEN, "Sign in again to continue.");
  }

  /**
   * What a successful sign-in hands back.
   *
   * @param accessToken the bearer token for API calls
   * @param refreshToken the token that gets the next access token
   * @param secondFactorSetupRequired whether the user must set up an authenticator app before the
   *     access token opens anything but their own account (KAN-182)
   */
  public record SignIn(
      IssuedAccessToken accessToken,
      RefreshTokens.IssuedRefreshToken refreshToken,
      boolean secondFactorSetupRequired) {}

  /**
   * What turning on the second step hands back.
   *
   * @param signIn the caller's new session
   * @param recoveryCodes the recovery codes, shown only now
   */
  public record SecondFactorOn(SignIn signIn, List<String> recoveryCodes) {

    /**
     * Copies the codes.
     *
     * @param signIn the caller's new session
     * @param recoveryCodes the codes
     */
    public SecondFactorOn {
      recoveryCodes = List.copyOf(recoveryCodes);
    }

    @Override
    public String toString() {
      return "SecondFactorOn[recoveryCodes=hidden]";
    }
  }
}

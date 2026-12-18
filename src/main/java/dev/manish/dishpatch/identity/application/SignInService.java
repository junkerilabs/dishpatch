package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.IssuedAccessToken;
import dev.manish.dishpatch.shared.security.TokenAudience;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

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

  private final UserRepository users;
  private final PasswordPolicy passwordPolicy;
  private final PasswordEncoder passwordEncoder;
  private final AuthenticationManager authenticationManager;
  private final AccessTokenIssuer accessTokens;
  private final RefreshTokens refreshTokens;

  /**
   * Sign-up and sign-in.
   *
   * @param users the user table
   * @param passwordPolicy the rules a new password must meet
   * @param passwordEncoder hashes new passwords
   * @param authenticationManager checks a sign-in's password and lockout
   * @param accessTokens issues the access token
   * @param refreshTokens starts the session
   */
  public SignInService(
      UserRepository users,
      PasswordPolicy passwordPolicy,
      PasswordEncoder passwordEncoder,
      AuthenticationManager authenticationManager,
      AccessTokenIssuer accessTokens,
      RefreshTokens refreshTokens) {
    this.users = users;
    this.passwordPolicy = passwordPolicy;
    this.passwordEncoder = passwordEncoder;
    this.authenticationManager = authenticationManager;
    this.accessTokens = accessTokens;
    this.refreshTokens = refreshTokens;
  }

  /**
   * Creates a customer account in the request's tenant. A taken email changes nothing and looks the
   * same to the caller; the password is checked and hashed either way, so the two cases take the
   * same time.
   *
   * @param email the email to sign in with
   * @param password the chosen password
   * @param name the name people read
   * @throws DomainException when the password breaks the policy
   */
  @Transactional
  public void register(String email, String password, String name) {
    passwordPolicy.check(password);
    String hash = passwordEncoder.encode(password);
    String normalized = User.normalizeEmail(email);
    if (users.findByEmail(normalized).isEmpty()) {
      users.save(new User(normalized, hash, name.strip(), Role.CUSTOMER));
    }
  }

  /**
   * Signs a user in to the request's tenant. Not one transaction: a wrong password must be counted
   * even though the sign-in fails.
   *
   * @param email the email
   * @param password the password
   * @return the access token and the refresh token for the cookie
   * @throws DomainException with {@link IdentityErrorCode#INVALID_CREDENTIALS} for an unknown
   *     email, a wrong password, or a locked or disabled account alike
   */
  public SignIn signIn(String email, String password) {
    SignInUser user;
    try {
      user =
          (SignInUser)
              authenticationManager
                  .authenticate(
                      UsernamePasswordAuthenticationToken.unauthenticated(email, password))
                  .getPrincipal();
    } catch (AuthenticationException e) {
      throw new DomainException(
          IdentityErrorCode.INVALID_CREDENTIALS, "The email or password is incorrect.");
    }
    TokenAudience audience = user.isStaff() ? TokenAudience.STAFF : TokenAudience.CUSTOMER;
    IssuedAccessToken accessToken =
        accessTokens.issueForTenant(audience, user.getId(), user.getTenantId(), user.roleNames());
    return new SignIn(accessToken, refreshTokens.startSession(user));
  }

  /**
   * What a successful sign-in hands back.
   *
   * @param accessToken the bearer token for API calls
   * @param refreshToken the token for the refresh cookie
   */
  public record SignIn(
      IssuedAccessToken accessToken, RefreshTokens.IssuedRefreshToken refreshToken) {}
}

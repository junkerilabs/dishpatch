package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.application.StaffAuthenticators.SignInCheck;
import java.io.Serial;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;

/**
 * Spring Security's password check, followed by the person's second step when they have one
 * (KAN-182). Both belong to one attempt: a wrong code counts towards the lockout like a wrong
 * password, and a right password alone does not clear the count.
 *
 * <p>The code travels in the token's details, the way Spring Security carries anything beyond the
 * password.
 */
final class SecondFactorAuthenticationProvider extends DaoAuthenticationProvider {

  private final StaffAuthenticators authenticators;

  /**
   * Creates the provider.
   *
   * @param accounts loads the account a sign-in names
   * @param authenticators checks the second step
   */
  SecondFactorAuthenticationProvider(SignInAccounts accounts, StaffAuthenticators authenticators) {
    super(accounts);
    this.authenticators = authenticators;
  }

  /**
   * A sign-in attempt.
   *
   * @param email the email
   * @param password the password
   * @param code the authenticator app's code or a recovery code, or {@code null}
   * @return what the authentication manager checks
   */
  static Authentication attempt(String email, String password, String code) {
    UsernamePasswordAuthenticationToken attempt =
        UsernamePasswordAuthenticationToken.unauthenticated(email, password);
    attempt.setDetails(code);
    return attempt;
  }

  @Override
  public Authentication authenticate(Authentication attempt) {
    Authentication signedIn = super.authenticate(attempt);
    SignInUser user = (SignInUser) signedIn.getPrincipal();
    SignInCheck check = authenticators.check(user.getId(), (String) attempt.getDetails());
    return switch (check) {
      case PASSED -> signedIn;
      case CODE_MISSING -> throw new CodeMissingException();
      case CODE_WRONG -> throw new CodeWrongException();
    };
  }

  /** The password was right and the account has a second step, but the attempt had no code. */
  static final class CodeMissingException extends AuthenticationException {

    @Serial private static final long serialVersionUID = 1L;

    CodeMissingException() {
      super("A second step is needed");
    }
  }

  /** The password was right and the code was not. */
  static final class CodeWrongException extends BadCredentialsException {

    @Serial private static final long serialVersionUID = 1L;

    CodeWrongException() {
      super("The second step's code is wrong");
    }
  }
}

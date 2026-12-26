package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.springframework.security.authentication.password.CompromisedPasswordChecker;
import org.springframework.stereotype.Component;

/**
 * The rules a new password must meet, applied on sign-up, password change and reset.
 *
 * <p>Length and a leaked-password check only, with no composition rules (OWASP ASVS, NIST SP
 * 800-63B). Request bodies also put {@link #MIN_LENGTH} in a {@code @Size} so the field error shows
 * up with the other validation errors.
 */
@Component
public class PasswordPolicy {

  /** The shortest password accepted. */
  public static final int MIN_LENGTH = 8;

  /**
   * The longest password accepted, in UTF-8 bytes (BR-003). The limit comes from bcrypt, which uses
   * only the first 72 bytes; Argon2id has none, and the approved rule stays. Any 72 ASCII
   * characters fit.
   */
  public static final int MAX_BYTES = 72;

  private final CompromisedPasswordChecker compromisedPasswords;

  /**
   * Creates the policy.
   *
   * @param compromisedPasswords the leaked-password check
   */
  public PasswordPolicy(CompromisedPasswordChecker compromisedPasswords) {
    this.compromisedPasswords = Objects.requireNonNull(compromisedPasswords);
  }

  /**
   * Refuses a password that breaks the policy.
   *
   * @param password the new password, as typed
   * @throws DomainException with {@link IdentityErrorCode#PASSWORD_TOO_SHORT}, {@link
   *     IdentityErrorCode#PASSWORD_TOO_LONG} or {@link IdentityErrorCode#PASSWORD_COMPROMISED}
   */
  public void check(String password) {
    if (password == null || password.codePointCount(0, password.length()) < MIN_LENGTH) {
      throw new DomainException(
          IdentityErrorCode.PASSWORD_TOO_SHORT, "Use at least " + MIN_LENGTH + " characters.");
    }
    if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
      throw new DomainException(
          IdentityErrorCode.PASSWORD_TOO_LONG,
          "Use at most " + MAX_BYTES + " characters (fewer with accented letters or emoji).");
    }
    if (compromisedPasswords.check(password).isCompromised()) {
      throw new DomainException(
          IdentityErrorCode.PASSWORD_COMPROMISED,
          "This password appears in known data breaches. Choose a different one.");
    }
  }
}

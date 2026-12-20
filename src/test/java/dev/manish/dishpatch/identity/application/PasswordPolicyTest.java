package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.TestData;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.password.CompromisedPasswordDecision;

class PasswordPolicyTest {

  /** An emoji outside the Basic Multilingual Plane: 1 character, 2 chars in Java, 4 UTF-8 bytes. */
  private static final String PIZZA = new String(Character.toChars(0x1F355));

  private final String leaked = TestData.password();
  private final PasswordPolicy policy =
      new PasswordPolicy(password -> new CompromisedPasswordDecision(leaked.equals(password)));

  @Test
  void check_eightCharacters_isAccepted() {
    assertThatCode(() -> policy.check("a".repeat(8))).doesNotThrowAnyException();
  }

  @Test
  void check_sevenCharacters_isTooShort() {
    assertRefused("a".repeat(7), IdentityErrorCode.PASSWORD_TOO_SHORT);
  }

  @Test
  void check_null_isTooShort() {
    assertRefused(null, IdentityErrorCode.PASSWORD_TOO_SHORT);
  }

  @Test
  void check_sevenEmoji_isTooShortThoughLongInBytes() {
    assertRefused(PIZZA.repeat(7), IdentityErrorCode.PASSWORD_TOO_SHORT);
  }

  @Test
  void check_72AsciiCharacters_isAccepted() {
    assertThatCode(() -> policy.check("a".repeat(72))).doesNotThrowAnyException();
  }

  @Test
  void check_73AsciiCharacters_isTooLong() {
    assertRefused("a".repeat(73), IdentityErrorCode.PASSWORD_TOO_LONG);
  }

  @Test
  void check_emojiOverTheByteLimit_isTooLong() {
    // 19 emoji are 76 bytes in UTF-8, over bcrypt's 72.
    assertRefused(PIZZA.repeat(19), IdentityErrorCode.PASSWORD_TOO_LONG);
  }

  @Test
  void check_leakedPassword_isCompromised() {
    assertRefused(leaked, IdentityErrorCode.PASSWORD_COMPROMISED);
  }

  private void assertRefused(String password, IdentityErrorCode code) {
    assertThatThrownBy(() -> policy.check(password))
        .isInstanceOfSatisfying(
            DomainException.class, failure -> assertThat(failure.code()).isEqualTo(code));
  }
}

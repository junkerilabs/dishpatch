package dev.manish.dishpatch.identity;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.TestData;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** The account emails keep the address, name and link out of logs. */
class AccountMailTest {

  private final String email = TestData.email();
  private final String name = TestData.fullName();
  private final String token = TestData.secret("", 32);

  @Test
  void passwordResetMail_toString_leavesOutTheAddressAndTheLink() {
    PasswordResetMail mail =
        new PasswordResetMail(
            email,
            name,
            "https://shop.test/reset-password?token=" + token,
            Instant.parse("2026-12-19T08:00:00Z"),
            true);

    assertThat(mail.toString())
        .isEqualTo("PasswordResetMail[expiresAt=2026-12-19T08:00:00Z]")
        .doesNotContain(email, token, name);
  }

  @Test
  void passwordChangedMail_toString_leavesOutTheAddressAndTheName() {
    PasswordChangedMail mail = new PasswordChangedMail(email, name, true);

    assertThat(mail.toString()).doesNotContain(email, name);
  }

  @Test
  void emailChangeMail_toString_leavesOutTheAddressAndTheLink() {
    EmailChangeMail mail =
        new EmailChangeMail(
            email,
            name,
            "https://shop.test/confirm-email?token=" + token,
            Instant.parse("2026-12-20T08:00:00Z"),
            true);

    assertThat(mail.toString())
        .isEqualTo("EmailChangeMail[expiresAt=2026-12-20T08:00:00Z]")
        .doesNotContain(email, token, name);
  }

  @Test
  void emailChangedMail_toString_leavesOutTheAddressAndTheName() {
    EmailChangedMail mail = new EmailChangedMail(email, name, true);

    assertThat(mail.toString()).doesNotContain(email, name);
  }
}

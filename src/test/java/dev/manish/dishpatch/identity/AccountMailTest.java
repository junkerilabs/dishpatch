package dev.manish.dishpatch.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/** The account emails keep the address, name and link out of logs. */
class AccountMailTest {

  @Test
  void passwordResetMail_toString_leavesOutTheAddressAndTheLink() {
    PasswordResetMail mail =
        new PasswordResetMail(
            "ana@example.com",
            "Ana",
            "https://shop.test/reset-password?token=secret-token",
            Instant.parse("2026-12-19T08:00:00Z"));

    assertThat(mail.toString())
        .isEqualTo("PasswordResetMail[expiresAt=2026-12-19T08:00:00Z]")
        .doesNotContain("ana@example.com", "secret-token", "Ana");
  }

  @Test
  void passwordChangedMail_toString_leavesOutTheAddressAndTheName() {
    PasswordChangedMail mail = new PasswordChangedMail("ana@example.com", "Ana");

    assertThat(mail.toString()).doesNotContain("ana@example.com", "Ana");
  }

  @Test
  void emailChangeMail_toString_leavesOutTheAddressAndTheLink() {
    EmailChangeMail mail =
        new EmailChangeMail(
            "ana.lima@example.com",
            "Ana",
            "https://shop.test/confirm-email?token=secret-token",
            Instant.parse("2026-12-20T08:00:00Z"));

    assertThat(mail.toString())
        .isEqualTo("EmailChangeMail[expiresAt=2026-12-20T08:00:00Z]")
        .doesNotContain("ana.lima@example.com", "secret-token", "Ana");
  }

  @Test
  void emailChangedMail_toString_leavesOutTheAddressAndTheName() {
    EmailChangedMail mail = new EmailChangedMail("ana@example.com", "Ana");

    assertThat(mail.toString()).doesNotContain("ana@example.com", "Ana");
  }
}

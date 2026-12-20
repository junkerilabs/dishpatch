package dev.manish.dishpatch.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class InvitationMailTest {

  @Test
  void toString_leavesOutTheAddressAndTheLink() {
    InvitationMail mail =
        new InvitationMail(
            "nina@example.com",
            "Nina",
            "MANAGER",
            "https://shop.test/accept-invite?token=secret-token",
            Instant.EPOCH);

    assertThat(mail.toString())
        .doesNotContain("nina@example.com", "secret-token")
        .contains("MANAGER");
  }
}

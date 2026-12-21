package dev.manish.dishpatch.identity;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.TestData;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class InvitationMailTest {

  @Test
  void toString_leavesOutTheAddressAndTheLink() {
    String address = TestData.email();
    String inviteCode = TestData.hex(32);
    InvitationMail mail =
        new InvitationMail(
            address,
            TestData.fullName(),
            "MANAGER",
            "https://shop.test/accept-invite?token=%s".formatted(inviteCode),
            Instant.EPOCH);

    assertThat(mail.toString()).doesNotContain(address, inviteCode).contains("MANAGER");
  }
}

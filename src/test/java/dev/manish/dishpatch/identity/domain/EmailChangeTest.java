package dev.manish.dishpatch.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.TestData;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EmailChangeTest {

  private static final Instant EXPIRES = Instant.parse("2027-01-02T00:00:00Z");

  private final String oldEmail = TestData.email();
  private final String newEmail = TestData.email();

  @Test
  void newRequest_hasNoTokenAndIsPendingUntilItExpires() {
    EmailChange change =
        new EmailChange(
            UUID.randomUUID(), oldEmail, " " + newEmail.toUpperCase(Locale.ROOT) + " ", EXPIRES);

    assertThat(change.getNewEmail()).isEqualTo(newEmail);
    assertThat(change.getTokenHash()).isEmpty();
    assertThat(change.getUsedAt()).isEmpty();
    assertThat(change.isPendingAt(EXPIRES.minusSeconds(1))).isTrue();
    assertThat(change.isPendingAt(EXPIRES)).isFalse();
  }

  @Test
  void confirmedRequest_keepsItsTokenAndIsNoLongerPending() {
    EmailChange change = new EmailChange(UUID.randomUUID(), oldEmail, newEmail, EXPIRES);
    Instant confirmed = EXPIRES.minusSeconds(60);
    String tokenHash = TestData.hex(64);

    change.issueToken(tokenHash);
    change.markUsed(confirmed);

    assertThat(change.getTokenHash()).contains(tokenHash);
    assertThat(change.getUsedAt()).contains(confirmed);
    assertThat(change.isPendingAt(confirmed)).isFalse();
  }
}

package dev.manish.dishpatch.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EmailChangeTest {

  private static final Instant EXPIRES = Instant.parse("2027-01-02T00:00:00Z");

  @Test
  void newRequest_hasNoTokenAndIsPendingUntilItExpires() {
    EmailChange change =
        new EmailChange(UUID.randomUUID(), "ada@pasta.test", " New@Pasta.Test ", EXPIRES);

    assertThat(change.getNewEmail()).isEqualTo("new@pasta.test");
    assertThat(change.getTokenHash()).isEmpty();
    assertThat(change.getUsedAt()).isEmpty();
    assertThat(change.isPendingAt(EXPIRES.minusSeconds(1))).isTrue();
    assertThat(change.isPendingAt(EXPIRES)).isFalse();
  }

  @Test
  void confirmedRequest_keepsItsTokenAndIsNoLongerPending() {
    EmailChange change =
        new EmailChange(UUID.randomUUID(), "ada@pasta.test", "new@pasta.test", EXPIRES);
    Instant confirmed = EXPIRES.minusSeconds(60);

    change.issueToken("a".repeat(64));
    change.markUsed(confirmed);

    assertThat(change.getTokenHash()).contains("a".repeat(64));
    assertThat(change.getUsedAt()).contains(confirmed);
    assertThat(change.isPendingAt(confirmed)).isFalse();
  }
}

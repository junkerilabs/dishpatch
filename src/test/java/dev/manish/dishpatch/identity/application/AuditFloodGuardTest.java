package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class AuditFloodGuardTest {

  @Test
  void repeatedEntries_areCappedPerKeyAndWindow() {
    AuditFloodGuard guard =
        new AuditFloodGuard(Clock.fixed(Instant.parse("2027-01-01T12:00:00Z"), ZoneOffset.UTC));

    for (int i = 0; i < 20; i++) {
      assertThat(guard.allow("ACCESS_DENIED:user-1")).isTrue();
    }
    assertThat(guard.allow("ACCESS_DENIED:user-1")).isFalse();
    assertThat(guard.allow("ACCESS_DENIED:user-2")).isTrue();
  }
}

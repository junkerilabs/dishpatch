package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class AuditFloodGuardTest {

  private final AtomicLong nanos = new AtomicLong();
  private final AuditFloodGuard guard = new AuditFloodGuard(nanos::get);

  @Test
  void repeatedEntries_areCappedPerKeyAndWindow() {
    for (int i = 0; i < 20; i++) {
      assertThat(guard.allow("ACCESS_DENIED:user-1")).isTrue();
    }
    assertThat(guard.allow("ACCESS_DENIED:user-1")).isFalse();
    assertThat(guard.allow("ACCESS_DENIED:user-2")).isTrue();
  }

  @Test
  void aNewWindow_allowsEntriesAgain() {
    for (int i = 0; i < 21; i++) {
      guard.allow("ACCESS_DENIED:user-1");
    }
    assertThat(guard.allow("ACCESS_DENIED:user-1")).isFalse();

    nanos.addAndGet(Duration.ofMinutes(1).plusSeconds(1).toNanos());

    assertThat(guard.allow("ACCESS_DENIED:user-1")).isTrue();
  }

  @Test
  void manyKeys_stayBounded() {
    for (int i = 0; i < 20_000; i++) {
      assertThat(guard.allow("ACCESS_DENIED:user-%d".formatted(i))).isTrue();
    }

    assertThat(guard.heldWindows()).isLessThanOrEqualTo(AuditFloodGuard.MAX_KEYS);
  }
}

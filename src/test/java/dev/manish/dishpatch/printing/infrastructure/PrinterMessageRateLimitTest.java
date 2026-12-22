package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** One flooding printer is capped without affecting the others (KAN-272). */
class PrinterMessageRateLimitTest {

  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-22T00:00:00Z"));
  private final PrinterMessageRateLimit limit = new PrinterMessageRateLimit(clock);

  @Test
  void allow_underTheCap_allowsEveryMessage() {
    for (int i = 0; i < PrinterMessageRateLimit.MAX_MESSAGES_PER_WINDOW; i++) {
      assertThat(limit.allow("printer-1")).isTrue();
    }
  }

  @Test
  void allow_overTheCap_refusesThatPrinterOnly() {
    for (int i = 0; i < PrinterMessageRateLimit.MAX_MESSAGES_PER_WINDOW; i++) {
      limit.allow("printer-1");
    }

    assertThat(limit.allow("printer-1")).isFalse();
    assertThat(limit.allow("printer-2")).isTrue();
  }

  @Test
  void allow_afterTheWindow_allowsAgain() {
    for (int i = 0; i <= PrinterMessageRateLimit.MAX_MESSAGES_PER_WINDOW; i++) {
      limit.allow("printer-1");
    }
    clock.advance(PrinterMessageRateLimit.WINDOW);

    assertThat(limit.allow("printer-1")).isTrue();
  }

  /** A clock a test moves by hand. */
  private static final class MutableClock extends Clock {

    private Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    void advance(java.time.Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}

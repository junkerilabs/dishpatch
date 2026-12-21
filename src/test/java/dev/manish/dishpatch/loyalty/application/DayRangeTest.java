package dev.manish.dishpatch.loyalty.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** Local-day filters turned into instants, with the last day inclusive. */
class DayRangeTest {

  private static final LocalDate FIRST = LocalDate.of(2026, 12, 1);
  private static final LocalDate LAST = LocalDate.of(2026, 12, 2);

  @Test
  void of_runsFromTheFirstMidnightToTheMidnightAfterTheLastDay_inTheZone() {
    DayRange range = DayRange.of(FIRST, LAST, "America/New_York");

    assertThat(range.from()).isEqualTo(Instant.parse("2026-12-01T05:00:00Z"));
    assertThat(range.to()).isEqualTo(Instant.parse("2026-12-03T05:00:00Z"));
  }

  @Test
  void of_leavesOutBoundsNotGiven() {
    assertThat(DayRange.of(null, LAST, "UTC"))
        .isEqualTo(new DayRange(null, Instant.parse("2026-12-03T00:00:00Z")));
    assertThat(DayRange.of(FIRST, null, "UTC"))
        .isEqualTo(new DayRange(Instant.parse("2026-12-01T00:00:00Z"), null));
    assertThat(DayRange.of(null, null, "UTC")).isEqualTo(new DayRange(null, null));
  }

  @Test
  void of_refusesLastDayBeforeFirst_andUnknownZone() {
    assertThatThrownBy(() -> DayRange.of(LAST, FIRST, "UTC"))
        .isInstanceOfSatisfying(
            DomainException.class,
            refused ->
                assertThat(refused.code()).isEqualTo(LoyaltyErrorCode.LOYALTY_INVALID_PERIOD));
    assertThatThrownBy(() -> DayRange.of(FIRST, LAST, "Mars/Olympus"))
        .isInstanceOf(DomainException.class);
  }

  @Test
  void of_refusesLastDayWithNoNextMidnight() {
    assertThatThrownBy(() -> DayRange.of(FIRST, LocalDate.MAX, "UTC"))
        .isInstanceOfSatisfying(
            DomainException.class,
            refused ->
                assertThat(refused.code()).isEqualTo(LoyaltyErrorCode.LOYALTY_INVALID_PERIOD));
  }
}

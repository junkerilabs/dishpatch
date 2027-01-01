package dev.manish.dishpatch.timeclock.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.timeclock.domain.ShiftTimes.BreakTimes;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;

class ShiftTimesTest {

  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

  private static final Instant NINE = at("2026-12-30T09:00:00");
  private static final Instant FIVE = at("2026-12-30T17:00:00");

  @Test
  void worked_isWithoutUnpaidBreaks_andWithPaidOnes() {
    ShiftTimes times =
        new ShiftTimes(
            NINE,
            FIVE,
            List.of(
                pause(false, "2026-12-30T12:00:00", "2026-12-30T12:30:00"),
                pause(true, "2026-12-30T15:00:00", "2026-12-30T15:10:00")));

    assertThat(times.worked(FIVE)).isEqualTo(Duration.ofMinutes(7 * 60 + 30));
    assertThat(times.onBreak(false, FIVE)).isEqualTo(Duration.ofMinutes(30));
    assertThat(times.onBreak(true, FIVE)).isEqualTo(Duration.ofMinutes(10));
  }

  /** 9:02:59 to 17:00:01 reads 9:02 to 17:00, so it is 7 hours 58. */
  @Test
  void worked_goesByTheMinutesThatPeopleRead() {
    ShiftTimes times =
        new ShiftTimes(at("2026-12-30T09:02:59"), at("2026-12-30T17:00:01"), List.of());

    assertThat(times.worked(FIVE)).isEqualTo(Duration.ofMinutes(7 * 60 + 58));
  }

  @Test
  void worked_overMidnight_andOverClockChanges_isTheTimeThatPassed() {
    assertThat(hours("2026-12-30T18:00:00", "2026-12-31T02:00:00")).isEqualTo(8);
    // March 14, 2027: 2 AM becomes 3 AM. November 1, 2026: 2 AM becomes 1 AM.
    assertThat(hours("2027-03-13T20:00:00", "2027-03-14T04:00:00")).isEqualTo(7);
    assertThat(hours("2026-10-31T20:00:00", "2026-11-01T04:00:00")).isEqualTo(9);
  }

  @Test
  void worked_goesUpToNow_whileTheShiftGoesOn() {
    ShiftTimes working = new ShiftTimes(NINE, null, List.of());
    ShiftTimes onBreak =
        new ShiftTimes(NINE, null, List.of(new BreakTimes(false, at("2026-12-30T12:00:00"), null)));

    assertThat(working.worked(at("2026-12-30T13:00:00"))).isEqualTo(Duration.ofHours(4));
    assertThat(onBreak.worked(at("2026-12-30T13:00:00"))).isEqualTo(Duration.ofHours(3));
  }

  @Test
  void worked_withoutBeginning_isNothing() {
    assertThat(new ShiftTimes(null, FIVE, null).worked(FIVE)).isZero();
  }

  @Test
  void areInOrder_needsEveryTimeAfterTheOneBefore() {
    BreakTimes noon = pause(false, "2026-12-30T12:00:00", "2026-12-30T12:30:00");

    assertThat(new ShiftTimes(NINE, FIVE, List.of(noon)).areInOrder()).isTrue();
    assertThat(new ShiftTimes(NINE, null, List.of(noon)).areInOrder()).isTrue();
    BreakTimes goingOn = new BreakTimes(true, at("2026-12-30T15:00:00"), null);
    assertThat(new ShiftTimes(NINE, null, List.of(noon, goingOn)).areInOrder()).isTrue();

    assertThat(new ShiftTimes(null, FIVE, List.of()).areInOrder()).isFalse();
    assertThat(new ShiftTimes(FIVE, NINE, List.of()).areInOrder()).isFalse();
    assertThat(new ShiftTimes(NINE, NINE, List.of()).areInOrder()).isFalse();
    assertThat(new ShiftTimes(NINE, FIVE, List.of(goingOn)).areInOrder()).isFalse();
    for (BreakTimes wrong :
        List.of(
            pause(false, "2026-12-30T08:00:00", "2026-12-30T08:30:00"),
            pause(false, "2026-12-30T12:15:00", "2026-12-30T12:45:00"),
            pause(false, "2026-12-30T14:30:00", "2026-12-30T14:00:00"),
            pause(false, "2026-12-30T16:45:00", "2026-12-30T17:15:00"))) {
      assertThat(new ShiftTimes(NINE, FIVE, List.of(noon, wrong)).areInOrder())
          .as("%s", wrong)
          .isFalse();
    }
  }

  private static long hours(String from, String to) {
    return new ShiftTimes(at(from), at(to), List.of()).worked(FIVE).toHours();
  }

  private static BreakTimes pause(boolean paid, String from, String to) {
    return new BreakTimes(paid, at(from), at(to));
  }

  private static Instant at(String local) {
    return LocalDateTime.parse(local).atZone(NEW_YORK).toInstant();
  }
}

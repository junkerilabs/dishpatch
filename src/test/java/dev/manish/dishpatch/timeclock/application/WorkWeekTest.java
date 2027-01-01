package dev.manish.dishpatch.timeclock.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.timeclock.domain.ShiftTimes;
import dev.manish.dishpatch.timeclock.domain.TimeEntry;
import dev.manish.dishpatch.timeclock.domain.WeekRules;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WorkWeekTest {

  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
  private static final LocalDate MONDAY = LocalDate.of(2026, 12, 21);
  private static final Instant LATER = at("2027-01-01T12:00");

  /** Sunday evening into Monday morning counts on Sunday, in the week that ends then. */
  @Test
  void shiftOverMidnight_countsWholeInTheWeekItBegan() {
    List<TimeEntry> shifts =
        List.of(
            shift("2026-12-20T18:00", "2026-12-21T02:00"),
            shift("2026-12-21T00:00", "2026-12-21T01:00"),
            shift("2026-12-27T18:00", "2026-12-28T02:00"),
            shift("2026-12-28T00:00", "2026-12-28T05:00"));

    WorkWeek week = WorkWeek.of(MONDAY, shifts, NEW_YORK, LATER);

    assertThat(week.worked()).isEqualTo(Duration.ofHours(9));
    assertThat(week.shifts()).hasSize(2);
    assertThat(WorkWeek.dayOf(shifts.get(2), NEW_YORK)).isEqualTo(LocalDate.of(2026, 12, 27));
  }

  @Test
  void unfinishedAndRemovedShifts_addNothing() {
    TimeEntry removed = shift("2026-12-22T09:00", "2026-12-22T17:00");
    removed.remove(LATER);
    List<TimeEntry> shifts =
        List.of(
            shift("2026-12-21T09:00", "2026-12-21T17:00"),
            removed,
            shift("2026-12-23T09:00", null));

    WorkWeek week = WorkWeek.of(MONDAY, shifts, NEW_YORK, LATER);

    assertThat(week.worked()).isEqualTo(Duration.ofHours(8));
    assertThat(week.notCounted()).isEqualTo(1);
    assertThat(week.shifts()).hasSize(3);
  }

  @Test
  void overtime_isWhatIsAboveTheLimit_andNoneWithoutOne() {
    Duration worked = Duration.ofMinutes(43 * 60 + 15);

    assertThat(WeekRules.DEFAULT.overtime(worked)).isEqualTo(Duration.ofMinutes(195));
    assertThat(WeekRules.DEFAULT.overtime(Duration.ofHours(40))).isZero();
    assertThat(WeekRules.DEFAULT.overtime(Duration.ofHours(12))).isZero();
    assertThat(new WeekRules(DayOfWeek.SUNDAY, null, true, true, true).overtime(worked)).isZero();
  }

  @Test
  void startOfWeek_goesByTheLocationsFirstDay() {
    LocalDate wednesday = LocalDate.of(2026, 12, 23);

    assertThat(WeekRules.DEFAULT.startOfWeek(wednesday)).isEqualTo(MONDAY);
    assertThat(WeekRules.DEFAULT.startOfWeek(MONDAY)).isEqualTo(MONDAY);
    assertThat(new WeekRules(DayOfWeek.THURSDAY, 40, true, true, true).startOfWeek(wednesday))
        .isEqualTo(LocalDate.of(2026, 12, 17));
  }

  private static TimeEntry shift(String in, String out) {
    return new TimeEntry(
        UUID.randomUUID(),
        UUID.randomUUID(),
        "Ana",
        new ShiftTimes(at(in), out == null ? null : at(out), List.of()));
  }

  private static Instant at(String local) {
    return LocalDateTime.parse(local).atZone(NEW_YORK).toInstant();
  }
}

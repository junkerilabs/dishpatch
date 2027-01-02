package dev.manish.dishpatch.timeclock.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.error.DomainException;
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
import java.util.stream.IntStream;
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

    WorkWeek week = WorkWeek.of(MONDAY, shifts, NEW_YORK, WeekRules.DEFAULT, LATER);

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

    WorkWeek week = WorkWeek.of(MONDAY, shifts, NEW_YORK, WeekRules.DEFAULT, LATER);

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

  /** A pay period from the 1st to the 15th cuts the week of Monday the 11th after its Friday. */
  @Test
  void overtime_goesByTheWholeWeek_andLandsOnTheDaysItWasWorked() {
    LocalDate monday = LocalDate.of(2027, 1, 11);
    List<TimeEntry> shifts =
        IntStream.range(0, 7)
            .mapToObj(monday::plusDays)
            .map(day -> shift(day + "T09:00", day + "T18:00"))
            .toList();
    Instant now = at("2027-02-01T12:00");
    WorkWeek week = WorkWeek.of(monday, shifts, NEW_YORK, WeekRules.DEFAULT, now);
    WorkWeek first =
        week.within(new Days(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 15)), NEW_YORK, now);
    WorkWeek second =
        week.within(new Days(LocalDate.of(2027, 1, 16), LocalDate.of(2027, 1, 31)), NEW_YORK, now);

    // Nine hours a day: 36 by Thursday, so Friday has four regular hours and five over.
    assertThat(first.worked()).isEqualTo(Duration.ofHours(45));
    assertThat(first.overtime()).isEqualTo(Duration.ofHours(5));
    assertThat(second.worked()).isEqualTo(Duration.ofHours(18));
    assertThat(second.overtime()).isEqualTo(Duration.ofHours(18));
    assertThat(first.overtime().plus(second.overtime())).isEqualTo(week.overtime());
  }

  @Test
  void askedDays_areWholeWeeks_orAnyUpToOneYear() {
    LocalDate wednesday = LocalDate.of(2026, 12, 23);

    assertThat(new Days.Asked(null, null, 2).at(WeekRules.DEFAULT, wednesday))
        .isEqualTo(new Days(MONDAY, MONDAY.plusDays(13)));
    Days year = new Days(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));
    assertThat(new Days.Asked(year.first(), year.last(), 1).at(WeekRules.DEFAULT, wednesday))
        .isEqualTo(year);
    assertThat(year.weeks(WeekRules.DEFAULT))
        .hasSize(53)
        .startsWith(LocalDate.of(2025, 12, 29))
        .endsWith(LocalDate.of(2026, 12, 28));
    for (Days.Asked wrong :
        List.of(
            new Days.Asked(null, wednesday, 1),
            new Days.Asked(wednesday, MONDAY, 1),
            new Days.Asked(year.first(), LocalDate.of(2027, 1, 1), 1))) {
      assertThatThrownBy(() -> wrong.at(WeekRules.DEFAULT, wednesday))
          .isInstanceOf(DomainException.class);
    }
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

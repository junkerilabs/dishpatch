package dev.manish.dishpatch.reservation.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;

class SeatingTimesTest {

  private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");
  private static final LocalDate FRIDAY = LocalDate.parse("2027-03-12");
  private static final Instant MONDAY_NOON = Instant.parse("2027-03-08T18:00:00Z");

  @Test
  void on_givesEverySlotOfTheDay_fromTheFirstToTheLastSeating() {
    List<SeatingHours> week =
        List.of(
            hours(DayOfWeek.FRIDAY, "17:00", "18:10"),
            hours(DayOfWeek.FRIDAY, "11:30", "12:00"),
            hours(DayOfWeek.SATURDAY, "09:00", "10:00"));

    assertThat(local(FRIDAY, rules(30, 0, 14), week, MONDAY_NOON))
        .containsExactly("11:30", "12:00", "17:00", "17:30", "18:00");
  }

  @Test
  void on_leavesOutTimesTooSoon_andDatesTooFarAhead() {
    List<SeatingHours> week = List.of(hours(DayOfWeek.FRIDAY, "17:00", "19:00"));
    Instant fridayAtFive = Instant.parse("2027-03-12T23:00:00Z");

    assertThat(local(FRIDAY, rules(30, 60, 14), week, fridayAtFive))
        .containsExactly("18:00", "18:30", "19:00");
    assertThat(local(FRIDAY, rules(30, 0, 4), week, MONDAY_NOON)).hasSize(5);
    assertThat(local(FRIDAY, rules(30, 0, 3), week, MONDAY_NOON)).isEmpty();
    assertThat(local(FRIDAY.minusWeeks(1), rules(30, 0, 14), week, MONDAY_NOON)).isEmpty();
  }

  @Test
  void on_nightTheClocksGoForward_skipsTheMissingHour() {
    assertThat(
            SeatingTimes.on(
                LocalDate.parse("2027-03-13"),
                rules(30, 0, 14),
                List.of(hours(DayOfWeek.SATURDAY, "23:30", "03:00")),
                CHICAGO,
                MONDAY_NOON))
        .containsExactly(
            Instant.parse("2027-03-14T05:30:00Z"),
            Instant.parse("2027-03-14T06:00:00Z"),
            Instant.parse("2027-03-14T06:30:00Z"),
            Instant.parse("2027-03-14T07:00:00Z"),
            Instant.parse("2027-03-14T07:30:00Z"),
            // 3:00 AM comes right after 1:59 AM.
            Instant.parse("2027-03-14T08:00:00Z"));
  }

  @Test
  void on_nightTheClocksGoBack_offersTheRepeatedHourOnce() {
    assertThat(
            SeatingTimes.on(
                LocalDate.parse("2027-11-06"),
                rules(60, 0, 14),
                List.of(hours(DayOfWeek.SATURDAY, "23:00", "02:00")),
                CHICAGO,
                Instant.parse("2027-11-05T18:00:00Z")))
        .containsExactly(
            Instant.parse("2027-11-07T04:00:00Z"),
            Instant.parse("2027-11-07T05:00:00Z"),
            Instant.parse("2027-11-07T06:00:00Z"),
            // 2:00 AM is two hours after the first 1:00 AM.
            Instant.parse("2027-11-07T08:00:00Z"));
  }

  private static List<String> local(
      LocalDate date, BookingRules rules, List<SeatingHours> week, Instant now) {
    return SeatingTimes.on(date, rules, week, CHICAGO, now).stream()
        .map(time -> LocalTime.ofInstant(time, CHICAGO).toString())
        .toList();
  }

  private static BookingRules rules(int slotMinutes, int minNoticeMinutes, int maxDaysAhead) {
    return new BookingRules(true, slotMinutes, 90, 1, 8, 40, minNoticeMinutes, maxDaysAhead);
  }

  private static SeatingHours hours(DayOfWeek day, String first, String last) {
    return new SeatingHours(day, LocalTime.parse(first), LocalTime.parse(last));
  }
}

package dev.manish.dishpatch.location.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The rules the golden scenarios do not reach: special hours, early closures, next opening and
 * closing, and ready times, including the nights the clocks change. The open-now rows are in {@code
 * BusinessHoursScenarioTest}.
 */
class BusinessHoursTest {

  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
  private static final Duration BUFFER = Duration.ofMinutes(30);
  private static final OpeningWindow MONDAY_NINE_TO_FIVE =
      window(DayOfWeek.MONDAY, "09:00", "17:00");

  @Test
  void takesOrdersAt_noHoursAtAll_isClosed() {
    BusinessHours hours = hours(List.of(), Map.of(), BusinessHours.NOT_CLOSED, true);

    assertThat(hours.takesOrdersAt(at("2024-01-08T10:00:00-05:00"))).isFalse();
    assertThat(hours.nextOpening(at("2024-01-08T10:00:00-05:00"))).isEmpty();
    assertThat(hours.nextClosing(at("2024-01-08T10:00:00-05:00"))).isEmpty();
  }

  @Test
  void takesOrdersAt_secondsPastTheLastOrderMinute_stillCountAsThatMinute() {
    BusinessHours hours =
        hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), BusinessHours.NOT_CLOSED, true);

    assertThat(hours.takesOrdersAt(at("2024-01-08T16:30:59-05:00"))).isTrue();
  }

  @Test
  void openSince_isTheOpening_orTheEndOfAnEarlyClosure_andEmptyWhileClosed() {
    BusinessHours hours =
        hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), BusinessHours.NOT_CLOSED, true);
    BusinessHours closedTillNoon =
        hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), at("2024-01-08T12:00:00-05:00"), true);

    assertThat(hours.openSince(at("2024-01-08T13:00:00-05:00")))
        .contains(at("2024-01-08T09:00:00-05:00"));
    assertThat(hours.openSince(at("2024-01-08T08:59:00-05:00"))).isEmpty();
    assertThat(hours.openSince(at("2024-01-08T17:00:00-05:00"))).isEmpty();
    assertThat(closedTillNoon.openSince(at("2024-01-08T11:00:00-05:00"))).isEmpty();
    assertThat(closedTillNoon.openSince(at("2024-01-08T13:00:00-05:00")))
        .contains(at("2024-01-08T12:00:00-05:00"));
  }

  @Test
  void lastClosing_isTheEndOfTheLastOpening_lunchAndNightsIncluded() {
    BusinessHours hours =
        hours(
            List.of(
                window(DayOfWeek.MONDAY, "11:00", "14:00"),
                window(DayOfWeek.MONDAY, "17:00", "01:00")),
            Map.of(),
            BusinessHours.NOT_CLOSED,
            true);

    assertThat(hours.lastClosing(at("2024-01-08T13:00:00-05:00"))).isEmpty();
    assertThat(hours.lastClosing(at("2024-01-08T14:00:00-05:00")))
        .contains(at("2024-01-08T14:00:00-05:00"));
    assertThat(hours.lastClosing(at("2024-01-09T00:30:00-05:00")))
        .contains(at("2024-01-08T14:00:00-05:00"));
    assertThat(hours.lastClosing(at("2024-01-09T09:00:00-05:00")))
        .contains(at("2024-01-09T01:00:00-05:00"));
    assertThat(everyDay("00:00", "00:00", Map.of()).lastClosing(at("2024-01-08T10:00:00-05:00")))
        .isEmpty();
  }

  @Test
  void takesOrdersAt_lunchBreakBetweenTwoWindows_isClosed() {
    BusinessHours hours =
        hours(
            List.of(
                window(DayOfWeek.MONDAY, "11:00", "14:00"),
                window(DayOfWeek.MONDAY, "17:00", "22:00")),
            Map.of(),
            BusinessHours.NOT_CLOSED,
            true);

    assertThat(hours.takesOrdersAt(at("2024-01-08T15:00:00-05:00"))).isFalse();
    assertThat(hours.nextOpening(at("2024-01-08T15:00:00-05:00")))
        .contains(at("2024-01-08T17:00:00-05:00"));
  }

  @Test
  void takesOrdersAt_lateHoursRunningIntoTheNextDaysEarlyHours_joinIntoOneOpening() {
    BusinessHours hours =
        hours(
            List.of(
                window(DayOfWeek.MONDAY, "11:00", "00:00"),
                window(DayOfWeek.TUESDAY, "00:00", "02:00")),
            Map.of(),
            BusinessHours.NOT_CLOSED,
            true);

    assertThat(hours.takesOrdersAt(at("2024-01-08T23:45:00-05:00"))).isTrue();
    assertThat(hours.nextClosing(at("2024-01-08T23:45:00-05:00")))
        .contains(at("2024-01-09T02:00:00-05:00"));
  }

  @Test
  void takesOrdersAt_allDayEveryDay_isOpenAtMidnight() {
    List<OpeningWindow> week =
        List.of(DayOfWeek.values()).stream().map(day -> window(day, "00:00", "00:00")).toList();
    BusinessHours hours = hours(week, Map.of(), BusinessHours.NOT_CLOSED, true);

    assertThat(hours.takesOrdersAt(at("2024-01-08T00:00:00-05:00"))).isTrue();
    assertThat(hours.takesOrdersAt(at("2024-01-08T23:59:00-05:00"))).isTrue();
  }

  @Test
  void takesOrdersAt_specialClosedDate_replacesTheWeeklyHours() {
    BusinessHours hours =
        hours(
            List.of(MONDAY_NINE_TO_FIVE),
            Map.of(LocalDate.of(2024, 1, 8), Optional.empty()),
            BusinessHours.NOT_CLOSED,
            true);

    assertThat(hours.takesOrdersAt(at("2024-01-08T10:00:00-05:00"))).isFalse();
    assertThat(hours.nextOpening(at("2024-01-08T10:00:00-05:00")))
        .contains(at("2024-01-15T09:00:00-05:00"));
  }

  @Test
  void takesOrdersAt_specialHoursOnAnUsuallyClosedDay_opensThatDay() {
    BusinessHours hours =
        hours(
            List.of(MONDAY_NINE_TO_FIVE),
            Map.of(
                LocalDate.of(2024, 1, 9), Optional.of(window(DayOfWeek.TUESDAY, "12:00", "15:00"))),
            BusinessHours.NOT_CLOSED,
            true);

    assertThat(hours.takesOrdersAt(at("2024-01-09T13:00:00-05:00"))).isTrue();
  }

  @Test
  void takesOrdersAt_specialClosureTheDayAfterLateHours_keepsTheLateHours() {
    BusinessHours hours =
        hours(
            List.of(window(DayOfWeek.FRIDAY, "18:00", "02:00")),
            Map.of(LocalDate.of(2026, 12, 26), Optional.empty()),
            BusinessHours.NOT_CLOSED,
            true);

    assertThat(hours.takesOrdersAt(at("2026-12-26T01:00:00-05:00"))).isTrue();
  }

  @Test
  void takesOrdersAt_duringAnEarlyClosure_isClosedAndReopensWhenItEnds() {
    Instant closedUntil = at("2024-01-08T13:00:00-05:00");
    BusinessHours hours = hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), closedUntil, true);

    assertThat(hours.isOpenAt(at("2024-01-08T10:00:00-05:00"))).isTrue();
    assertThat(hours.takesOrdersAt(at("2024-01-08T10:00:00-05:00"))).isFalse();
    assertThat(hours.nextOpening(at("2024-01-08T10:00:00-05:00"))).contains(closedUntil);
    assertThat(hours.takesOrdersAt(closedUntil)).isTrue();
  }

  @Test
  void nextOpening_earlyClosurePastTheLastOrderTime_isTheNextDaysOpening() {
    BusinessHours hours =
        hours(
            List.of(MONDAY_NINE_TO_FIVE, window(DayOfWeek.TUESDAY, "09:00", "17:00")),
            Map.of(),
            at("2024-01-09T00:00:00-05:00"),
            true);

    assertThat(hours.nextOpening(at("2024-01-08T12:00:00-05:00")))
        .contains(at("2024-01-09T09:00:00-05:00"));
  }

  @Test
  void takesOrdersAt_orderingPaused_isClosedWithNoNextOpening() {
    BusinessHours hours =
        hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), BusinessHours.NOT_CLOSED, false);

    assertThat(hours.takesOrdersAt(at("2024-01-08T10:00:00-05:00"))).isFalse();
    assertThat(hours.nextOpening(at("2024-01-08T10:00:00-05:00"))).isEmpty();
    assertThat(
            hours.readyTimes(
                at("2024-01-08T10:00:00-05:00"), Duration.ofMinutes(20), Duration.ofMinutes(15), 4))
        .isEmpty();
  }

  @Test
  void nextOpening_whileTakingOrders_isEmpty() {
    BusinessHours hours =
        hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), BusinessHours.NOT_CLOSED, true);

    assertThat(hours.nextOpening(at("2024-01-08T10:00:00-05:00"))).isEmpty();
  }

  @Test
  void nextOpening_afterTheLastOrderTimeButBeforeClosing_isNextWeek() {
    BusinessHours hours =
        hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), BusinessHours.NOT_CLOSED, true);

    assertThat(hours.nextOpening(at("2024-01-08T16:45:00-05:00")))
        .contains(at("2024-01-15T09:00:00-05:00"));
    assertThat(hours.nextClosing(at("2024-01-08T16:45:00-05:00")))
        .contains(at("2024-01-08T17:00:00-05:00"));
  }

  @Test
  void nextClosing_whenClosed_isTheEndOfTheNextOpening() {
    BusinessHours hours =
        hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), BusinessHours.NOT_CLOSED, true);

    assertThat(hours.nextClosing(at("2024-01-08T08:00:00-05:00")))
        .contains(at("2024-01-08T17:00:00-05:00"));
  }

  @Test
  void nextClosing_openAroundTheClock_isEmpty() {
    BusinessHours hours = everyDay("00:00", "00:00", Map.of());
    Instant now = at("2024-01-08T10:00:00-05:00");

    assertThat(hours.isOpenAt(now)).isTrue();
    assertThat(hours.nextClosing(now)).isEmpty();
  }

  @Test
  void nextClosing_dayAndNightHoursThatTouch_isEmpty() {
    List<OpeningWindow> week =
        Stream.of(DayOfWeek.values())
            .flatMap(day -> Stream.of(window(day, "06:00", "18:00"), window(day, "18:00", "06:00")))
            .toList();
    BusinessHours hours = hours(week, Map.of(), BusinessHours.NOT_CLOSED, true);

    assertThat(hours.nextClosing(at("2024-01-08T10:00:00-05:00"))).isEmpty();
  }

  @ParameterizedTest(name = "closed on {0}: {1}")
  @CsvSource({
    // Asked on January 8, so February 8 is the last day looked at.
    "2024-01-11,2024-01-11T00:00:00-05:00",
    "2024-02-08,2024-02-08T00:00:00-05:00",
    // The last day looked at ends with a real closing.
    "2024-02-09,2024-02-09T00:00:00-05:00",
    // More than a month away.
    "2024-02-10,"
  })
  void nextClosing_openAroundTheClockButForOneDate_isWhenThatDateStarts(
      LocalDate closed, String closing) {
    BusinessHours hours = everyDay("00:00", "00:00", Map.of(closed, Optional.empty()));

    assertThat(hours.nextClosing(at("2024-01-08T10:00:00-05:00")))
        .isEqualTo(Optional.ofNullable(closing).map(BusinessHoursTest::at));
  }

  @Test
  void nextClosing_openAroundTheClockButForShorterHoursOnOneDate_isWhenThatDateStarts() {
    LocalDate holiday = LocalDate.of(2024, 1, 11);
    BusinessHours hours =
        everyDay(
            "00:00",
            "00:00",
            Map.of(holiday, Optional.of(window(DayOfWeek.THURSDAY, "10:00", "16:00"))));

    assertThat(hours.nextClosing(at("2024-01-08T10:00:00-05:00")))
        .contains(at("2024-01-11T00:00:00-05:00"));
    assertThat(hours.nextClosing(at("2024-01-11T08:00:00-05:00")))
        .contains(at("2024-01-11T16:00:00-05:00"));
  }

  @Test
  void nextClosing_everyDayPastMidnight_isTheEndOfTonight() {
    BusinessHours hours = everyDay("18:00", "02:00", Map.of());

    assertThat(hours.nextClosing(at("2024-01-08T20:00:00-05:00")))
        .contains(at("2024-01-09T02:00:00-05:00"));
    assertThat(hours.nextClosing(at("2024-01-09T01:00:00-05:00")))
        .contains(at("2024-01-09T02:00:00-05:00"));
  }

  @ParameterizedTest(name = "opens only on {0}: {1}")
  @CsvSource({
    // Opens on the last day looked at and closes after it.
    "2024-02-08,2024-02-09T02:00:00-05:00",
    // Does not open within a month.
    "2024-02-09,"
  })
  void nextClosing_closedUntilTheEndOfTheMonth_needsAnOpeningWithinIt(
      LocalDate open, String closing) {
    BusinessHours hours =
        hours(
            List.of(),
            Map.of(open, Optional.of(window(open.getDayOfWeek(), "18:00", "02:00"))),
            BusinessHours.NOT_CLOSED,
            true);

    assertThat(hours.nextClosing(at("2024-01-08T10:00:00-05:00")))
        .isEqualTo(Optional.ofNullable(closing).map(BusinessHoursTest::at));
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    // A window that starts in the hour the clocks skip opens that much later on the clock.
    "skipped hour,SUNDAY,02:30,05:00,2027-03-13T12:00:00-05:00,2027-03-14T03:30:00-04:00",
    // A window that starts in the hour the clocks repeat opens the first time round.
    "repeated hour,SUNDAY,01:30,05:00,2027-11-06T12:00:00-04:00,2027-11-07T01:30:00-04:00",
  })
  void nextOpening_onTheNightsTheClocksChange(
      String name, DayOfWeek day, String opens, String closes, String from, String expected) {
    BusinessHours hours =
        hours(List.of(window(day, opens, closes)), Map.of(), BusinessHours.NOT_CLOSED, true);

    assertThat(hours.nextOpening(at(from))).contains(at(expected));
  }

  @Test
  void readyTimes_fallOnTheStepAfterThePreparationTimeUpToClosing() {
    BusinessHours hours =
        hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), BusinessHours.NOT_CLOSED, true);

    List<Instant> times =
        hours.readyTimes(
            at("2024-01-08T16:07:00-05:00"), Duration.ofMinutes(20), Duration.ofMinutes(15), 4);

    assertThat(times)
        .containsExactly(
            at("2024-01-08T16:30:00-05:00"),
            at("2024-01-08T16:45:00-05:00"),
            at("2024-01-08T17:00:00-05:00"),
            at("2024-01-15T09:30:00-05:00"));
  }

  @Test
  void readyTimes_beforeOpening_startOnceTheKitchenHasHadThePreparationTime() {
    BusinessHours hours =
        hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), BusinessHours.NOT_CLOSED, true);

    List<Instant> times =
        hours.readyTimes(
            at("2024-01-08T06:00:00-05:00"), Duration.ofMinutes(20), Duration.ofMinutes(15), 2);

    assertThat(times)
        .containsExactly(at("2024-01-08T09:30:00-05:00"), at("2024-01-08T09:45:00-05:00"));
  }

  @Test
  void readyTimes_runOnToTheNextOpeningUpToTheLimit() {
    BusinessHours hours =
        hours(
            List.of(MONDAY_NINE_TO_FIVE, window(DayOfWeek.TUESDAY, "09:00", "17:00")),
            Map.of(),
            BusinessHours.NOT_CLOSED,
            true);

    List<Instant> times =
        hours.readyTimes(
            at("2024-01-08T16:50:00-05:00"), Duration.ofMinutes(10), Duration.ofMinutes(30), 2);

    assertThat(times)
        .containsExactly(at("2024-01-08T17:00:00-05:00"), at("2024-01-09T09:30:00-05:00"));
  }

  @Test
  void readyTimes_duringAnEarlyClosure_startAfterItEnds() {
    BusinessHours hours =
        hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), at("2024-01-08T13:00:00-05:00"), true);

    List<Instant> times =
        hours.readyTimes(
            at("2024-01-08T10:00:00-05:00"), Duration.ofMinutes(20), Duration.ofMinutes(15), 1);

    assertThat(times).containsExactly(at("2024-01-08T13:30:00-05:00"));
  }

  @Test
  void readyTimes_onTheNightClocksGoBack_listTheRepeatedHourTwice() {
    BusinessHours hours =
        hours(
            List.of(window(DayOfWeek.SATURDAY, "18:00", "03:00")),
            Map.of(),
            BusinessHours.NOT_CLOSED,
            true);

    List<Instant> times =
        hours.readyTimes(
            at("2027-11-07T00:40:00-04:00"), Duration.ofMinutes(5), Duration.ofMinutes(30), 4);

    assertThat(times)
        .containsExactly(
            at("2027-11-07T01:00:00-04:00"),
            at("2027-11-07T01:30:00-04:00"),
            at("2027-11-07T01:00:00-05:00"),
            at("2027-11-07T01:30:00-05:00"));
  }

  @ParameterizedTest
  @CsvSource({"0,1", "1,0"})
  void readyTimes_noStepOrNoLimit_isEmpty(long stepMinutes, int limit) {
    BusinessHours hours =
        hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), BusinessHours.NOT_CLOSED, true);

    assertThat(
            hours.readyTimes(
                at("2024-01-08T10:00:00-05:00"),
                Duration.ofMinutes(20),
                Duration.ofMinutes(stepMinutes),
                limit))
        .isEmpty();
  }

  @Test
  void of_readsTheLocationAndItsSpecialHours() {
    Location location =
        new Location(
            "main",
            "Main",
            new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
            "+12125550123",
            NEW_YORK,
            Currency.getInstance("USD"),
            "MS-");
    location.replaceWeeklyHours(List.of(MONDAY_NINE_TO_FIVE));
    SpecialHours holiday = SpecialHours.closed(UUID.randomUUID(), LocalDate.of(2024, 1, 15), null);

    BusinessHours hours = BusinessHours.of(location, List.of(holiday));

    assertThat(hours.takesOrdersAt(at("2024-01-08T16:30:00-05:00"))).isTrue();
    assertThat(hours.takesOrdersAt(at("2024-01-08T16:31:00-05:00"))).isFalse();
    assertThat(hours.nextOpening(at("2024-01-08T18:00:00-05:00")))
        .contains(at("2024-01-22T09:00:00-05:00"));
  }

  @Test
  void windowInsideAnotherOnTheSameDay_keepsTheLongerOpening() {
    BusinessHours hours =
        hours(
            List.of(MONDAY_NINE_TO_FIVE, window(DayOfWeek.MONDAY, "10:00", "12:00")),
            Map.of(),
            BusinessHours.NOT_CLOSED,
            true);

    assertThat(hours.takesOrdersAt(at("2024-01-08T16:00:00-05:00"))).isTrue();
    assertThat(hours.nextClosing(at("2024-01-08T11:00:00-05:00")))
        .contains(at("2024-01-08T17:00:00-05:00"));
  }

  @Test
  void nextOpening_whileClosedEarly_isWhenTheClosureEnds() {
    BusinessHours hours =
        hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), at("2024-01-08T13:00:00-05:00"), true);

    assertThat(hours.nextOpening(at("2024-01-08T11:00:00-05:00")))
        .contains(at("2024-01-08T13:00:00-05:00"));
  }

  @Test
  void readyTimes_startOnTheNextWholeStepAfterPreparation() {
    BusinessHours hours =
        hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), BusinessHours.NOT_CLOSED, true);
    Instant from = at("2024-01-08T10:00:30-05:00");
    Duration quarter = Duration.ofMinutes(15);

    assertThat(hours.readyTimes(from, quarter, quarter, 1))
        .containsExactly(at("2024-01-08T10:30:00-05:00"));
    assertThat(hours.readyTimes(from, quarter, Duration.ofSeconds(30), 1)).isEmpty();
    assertThat(hours.readyTimes(from, quarter, quarter, 0)).isEmpty();
  }

  @Test
  void pastClosure_changesNeitherTheNextOpeningNorTheReadyTimes() {
    BusinessHours hours =
        hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), at("2024-01-07T13:00:00-05:00"), true);
    Duration quarter = Duration.ofMinutes(15);

    assertThat(hours.nextOpening(at("2024-01-08T08:00:00-05:00")))
        .contains(at("2024-01-08T09:00:00-05:00"));
    assertThat(hours.readyTimes(at("2024-01-08T10:00:30-05:00"), quarter, quarter, 1))
        .containsExactly(at("2024-01-08T10:30:00-05:00"));
  }

  @Test
  void readyTimes_beforeOpening_startOnePreparationAfterTheDoorsOpen() {
    BusinessHours hours =
        hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), BusinessHours.NOT_CLOSED, true);
    Duration quarter = Duration.ofMinutes(15);

    assertThat(hours.readyTimes(at("2024-01-08T08:00:00-05:00"), quarter, quarter, 1))
        .containsExactly(at("2024-01-08T09:15:00-05:00"));
  }

  @Test
  void nextOpening_skipsAnOpeningShorterThanTheLastOrderBuffer() {
    BusinessHours hours =
        hours(
            List.of(MONDAY_NINE_TO_FIVE),
            Map.of(
                LocalDate.of(2024, 1, 8), Optional.of(window(DayOfWeek.MONDAY, "12:00", "12:20"))),
            BusinessHours.NOT_CLOSED,
            true);

    assertThat(hours.takesOrdersAt(at("2024-01-08T12:00:00-05:00"))).isFalse();
    assertThat(hours.nextOpening(at("2024-01-08T11:00:00-05:00")))
        .contains(at("2024-01-15T09:00:00-05:00"));
  }

  @Test
  void readyTimes_stepThatIsNotWholeMinutes_offersNothing() {
    BusinessHours hours =
        hours(List.of(MONDAY_NINE_TO_FIVE), Map.of(), BusinessHours.NOT_CLOSED, true);

    assertThat(
            hours.readyTimes(
                at("2024-01-08T10:00:00-05:00"), Duration.ofMinutes(20), Duration.ofSeconds(90), 4))
        .isEmpty();
  }

  @Test
  void readyTimes_onTheNightTheClocksGoBack_stayOnTheLocalStep() {
    BusinessHours hours =
        hours(
            List.of(window(DayOfWeek.SUNDAY, "00:00", "04:00")),
            Map.of(),
            BusinessHours.NOT_CLOSED,
            true);

    List<Instant> times =
        hours.readyTimes(
            at("2027-11-07T01:30:00-04:00"), Duration.ofMinutes(20), Duration.ofMinutes(45), 4);

    assertThat(times)
        .extracting(time -> time.atZone(NEW_YORK).toLocalTime().toSecondOfDay() / 60 % 45)
        .containsOnly(0);
    assertThat(times).isSorted().doesNotHaveDuplicates();
    assertThat(times.getFirst()).isAfterOrEqualTo(at("2027-11-07T01:50:00-04:00"));
  }

  @Test
  void constructor_withoutClosureValue_isRefused() {
    assertThatThrownBy(() -> new BusinessHours(NEW_YORK, List.of(), Map.of(), BUFFER, null, true))
        .isInstanceOf(NullPointerException.class);
  }

  private static BusinessHours everyDay(
      String opens, String closes, Map<LocalDate, Optional<OpeningWindow>> special) {
    List<OpeningWindow> week =
        Stream.of(DayOfWeek.values()).map(day -> window(day, opens, closes)).toList();
    return hours(week, special, BusinessHours.NOT_CLOSED, true);
  }

  private static BusinessHours hours(
      List<OpeningWindow> weekly,
      Map<LocalDate, Optional<OpeningWindow>> special,
      Instant closedUntil,
      boolean acceptingOrders) {
    return new BusinessHours(NEW_YORK, weekly, special, BUFFER, closedUntil, acceptingOrders);
  }

  private static OpeningWindow window(DayOfWeek day, String opens, String closes) {
    return new OpeningWindow(day, LocalTime.parse(opens), LocalTime.parse(closes));
  }

  private static Instant at(String offsetDateTime) {
    return OffsetDateTime.parse(offsetDateTime).toInstant();
  }
}

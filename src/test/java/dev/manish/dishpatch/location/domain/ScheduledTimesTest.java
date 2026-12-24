package dev.manish.dishpatch.location.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.location.domain.LocationSettings.ScheduledOrders;
import dev.manish.dishpatch.location.domain.ScheduledTimes.Refusal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Which later times a guest can order for, and why the others are refused (KAN-298). */
class ScheduledTimesTest {

  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
  private static final Duration PREPARATION = Duration.ofMinutes(20);

  /** Thursday noon; the location opens 11:00 to 14:00 every day. */
  private static final Instant NOW = at("2026-12-24T12:00:00-05:00");

  @Test
  void on_today_startsAfterThePreparationTime_andEndsAtClosing() {
    ScheduledTimes times = lunch(new ScheduledOrders(true, 14), NOW);

    assertThat(times.first()).contains(at("2026-12-24T12:30:00-05:00"));
    assertThat(times.on(LocalDate.of(2026, 12, 24)))
        .startsWith(at("2026-12-24T12:30:00-05:00"), at("2026-12-24T12:45:00-05:00"))
        .endsWith(at("2026-12-24T14:00:00-05:00"))
        .hasSize(7);
  }

  @Test
  void on_aLaterDay_startsOnceTheKitchenHadThePreparationTime() {
    ScheduledTimes times = lunch(new ScheduledOrders(true, 14), NOW);

    assertThat(times.on(LocalDate.of(2026, 12, 26)).getFirst())
        .isEqualTo(at("2026-12-26T11:30:00-05:00"));
  }

  @Test
  void lastDate_isTheLocationsOwnDate_plusTheDaysAhead() {
    // 23:00 in New York is already the next day in UTC.
    ScheduledTimes times = lunch(new ScheduledOrders(true, 2), at("2026-12-24T23:00:00-05:00"));

    assertThat(times.lastDate()).isEqualTo(LocalDate.of(2026, 12, 26));
    assertThat(times.on(LocalDate.of(2026, 12, 26))).isNotEmpty();
    assertThat(times.on(LocalDate.of(2026, 12, 27))).isEmpty();
  }

  @ParameterizedTest(name = "{0}: {1}")
  @CsvSource({
    "offered,2026-12-24T12:30:00-05:00,",
    "last of the last day,2027-01-07T14:00:00-05:00,",
    "in the past,2026-12-24T11:45:00-05:00,TOO_SOON",
    "less than the preparation time away,2026-12-24T12:15:00-05:00,TOO_SOON",
    "a day too far,2027-01-08T12:00:00-05:00,TOO_FAR_AHEAD",
    "closed then,2026-12-25T18:00:00-05:00,NOT_AVAILABLE",
    "open but the kitchen just started,2026-12-25T11:15:00-05:00,NOT_AVAILABLE",
    "between two offered times,2026-12-25T12:07:00-05:00,NOT_AVAILABLE",
  })
  void refusal_saysWhy(String name, String requested, Refusal expected) {
    ScheduledTimes times = lunch(new ScheduledOrders(true, 14), NOW);

    assertThat(times.refusal(at(requested))).isEqualTo(Optional.ofNullable(expected));
  }

  @Test
  void schedulingOff_offersAndTakesNothing() {
    ScheduledTimes times = lunch(ScheduledOrders.OFF, NOW);

    assertThat(times.first()).isEmpty();
    assertThat(times.refusal(at("2026-12-24T12:30:00-05:00"))).contains(Refusal.SCHEDULING_OFF);
  }

  @Test
  void specialClosedDate_offersNothingThatDay() {
    ScheduledTimes times =
        new ScheduledTimes(
            hours(
                window("11:00", "14:00"),
                Map.of(LocalDate.of(2026, 12, 25), Optional.empty()),
                BusinessHours.NOT_CLOSED),
            NEW_YORK,
            new ScheduledOrders(true, 14),
            PREPARATION,
            NOW);

    assertThat(times.on(LocalDate.of(2026, 12, 25))).isEmpty();
    assertThat(times.refusal(at("2026-12-25T12:00:00-05:00"))).contains(Refusal.NOT_AVAILABLE);
  }

  @Test
  void earlyClosure_stillOffersTheDaysAfterIt() {
    ScheduledTimes times =
        new ScheduledTimes(
            hours(window("11:00", "14:00"), Map.of(), at("2026-12-25T00:00:00-05:00")),
            NEW_YORK,
            new ScheduledOrders(true, 14),
            PREPARATION,
            NOW);

    assertThat(times.first()).contains(at("2026-12-25T11:30:00-05:00"));
  }

  @Test
  void theNightClocksGoForward_skipsTheHourThatDoesNotExist() {
    ScheduledTimes times = allNight(at("2027-03-13T12:00:00-05:00"));

    assertThat(times.on(LocalDate.of(2027, 3, 14)))
        .contains(at("2027-03-14T01:45:00-05:00"), at("2027-03-14T03:00:00-04:00"))
        // 00:20 to 24:00 on a 23 hour day, less the times before the preparation time.
        .doesNotHaveDuplicates()
        .hasSize(23 * 4);
  }

  @Test
  void theNightClocksGoBack_offersTheRepeatedHourTwice_andTakesBoth() {
    ScheduledTimes times = allNight(at("2027-11-06T12:00:00-04:00"));

    assertThat(times.on(LocalDate.of(2027, 11, 7))).doesNotHaveDuplicates().hasSize(25 * 4);
    assertThat(times.refusal(at("2027-11-07T01:30:00-04:00"))).isEmpty();
    assertThat(times.refusal(at("2027-11-07T01:30:00-05:00"))).isEmpty();
  }

  private static ScheduledTimes lunch(ScheduledOrders settings, Instant now) {
    return new ScheduledTimes(
        hours(window("11:00", "14:00"), Map.of(), BusinessHours.NOT_CLOSED),
        NEW_YORK,
        settings,
        PREPARATION,
        now);
  }

  private static ScheduledTimes allNight(Instant now) {
    return new ScheduledTimes(
        hours(window("00:00", "00:00"), Map.of(), BusinessHours.NOT_CLOSED),
        NEW_YORK,
        new ScheduledOrders(true, 3),
        PREPARATION,
        now);
  }

  private static BusinessHours hours(
      List<OpeningWindow> week,
      Map<LocalDate, Optional<OpeningWindow>> special,
      Instant closedUntil) {
    return new BusinessHours(NEW_YORK, week, special, Duration.ofMinutes(30), closedUntil, true);
  }

  /** The same window every day of the week. */
  private static List<OpeningWindow> window(String opens, String closes) {
    return Arrays.stream(DayOfWeek.values())
        .map(day -> new OpeningWindow(day, LocalTime.parse(opens), LocalTime.parse(closes)))
        .toList();
  }

  private static Instant at(String time) {
    return OffsetDateTime.parse(time).toInstant();
  }
}

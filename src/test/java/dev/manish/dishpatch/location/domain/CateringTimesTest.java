package dev.manish.dishpatch.location.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.location.domain.ScheduledTimes.Refusal;
import java.math.BigDecimal;
import java.time.DayOfWeek;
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

/** Which times a guest can order catering for, and why the others are refused (KAN-304). */
class CateringTimesTest {

  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

  /** Monday noon; catering is handed over 10:00 to 12:00 every day, with two days' notice. */
  private static final Instant NOW = at("2027-01-04T12:00:00-05:00");

  @Test
  void on_eachDateFromTheNotice_offersEveryQuarterHour_theLastOneIncluded() {
    CateringTimes times = times(rules(2, 60), Map.of(), BusinessHours.NOT_CLOSED);

    assertThat(times.on(LocalDate.of(2027, 1, 5))).isEmpty();
    assertThat(times.on(LocalDate.of(2027, 1, 6)))
        .startsWith(at("2027-01-06T10:00:00-05:00"), at("2027-01-06T10:15:00-05:00"))
        .endsWith(at("2027-01-06T12:00:00-05:00"))
        .hasSize(9);
    assertThat(times.first()).contains(at("2027-01-06T10:00:00-05:00"));
    // Further ahead than the storefront looks for everyday orders.
    assertThat(times.lastDate()).isEqualTo(LocalDate.of(2027, 3, 5));
    assertThat(times.on(times.lastDate())).hasSize(9);
    assertThat(times.on(LocalDate.of(2027, 3, 6))).isEmpty();
  }

  @Test
  void on_theSameDay_leavesTheKitchenItsPreparationTime() {
    CateringTimes times =
        new CateringTimes(
            NEW_YORK,
            rules(0, 14),
            daily(),
            Map.of(),
            BusinessHours.NOT_CLOSED,
            at("2027-01-04T08:50:00-05:00"));

    // Two hours after 8:50, on the next quarter hour.
    assertThat(times.first()).contains(at("2027-01-04T11:00:00-05:00"));
    assertThat(times.refusal(at("2027-01-04T10:45:00-05:00"))).contains(Refusal.TOO_SOON);
  }

  @Test
  void specialDates_closeTheDay_orKeepOnlyTheTimesTheDoorsAreOpen() {
    LocalDate closed = LocalDate.of(2027, 1, 6);
    LocalDate shortDay = LocalDate.of(2027, 1, 7);
    CateringTimes times =
        times(
            rules(2, 60),
            Map.of(
                closed,
                Optional.empty(),
                shortDay,
                Optional.of(
                    new OpeningWindow(
                        DayOfWeek.THURSDAY, LocalTime.of(9, 0), LocalTime.of(11, 0)))),
            BusinessHours.NOT_CLOSED);

    assertThat(times.on(closed)).isEmpty();
    assertThat(times.refusal(at("2027-01-06T10:00:00-05:00"))).contains(Refusal.NOT_AVAILABLE);
    assertThat(times.on(shortDay))
        .startsWith(at("2027-01-07T10:00:00-05:00"))
        .endsWith(at("2027-01-07T10:45:00-05:00"));
    assertThat(times.first()).contains(at("2027-01-07T10:00:00-05:00"));
  }

  @Test
  void closureThatRunsOn_offersNothingUntilItEnds() {
    CateringTimes times = times(rules(2, 60), Map.of(), at("2027-01-07T11:00:00-05:00"));

    assertThat(times.on(LocalDate.of(2027, 1, 6))).isEmpty();
    assertThat(times.first()).contains(at("2027-01-07T11:00:00-05:00"));
  }

  @ParameterizedTest(name = "{0}: {1}")
  @CsvSource({
    "offered,2027-01-06T10:00:00-05:00,",
    "last of the last day,2027-03-05T12:00:00-05:00,",
    "in the past,2027-01-04T10:00:00-05:00,TOO_SOON",
    "under the notice,2027-01-05T12:00:00-05:00,TOO_SOON",
    "a day too far,2027-03-06T10:00:00-05:00,TOO_FAR_AHEAD",
    "after the hours,2027-01-06T12:15:00-05:00,NOT_AVAILABLE",
    "between two offered times,2027-01-06T10:07:00-05:00,NOT_AVAILABLE",
  })
  void refusal_saysWhy(String name, String requested, Refusal expected) {
    CateringTimes times = times(rules(2, 60), Map.of(), BusinessHours.NOT_CLOSED);

    assertThat(times.refusal(at(requested))).isEqualTo(Optional.ofNullable(expected));
  }

  @Test
  void cateringOff_offersAndTakesNothing() {
    CateringTimes times = times(CateringRules.DEFAULT, Map.of(), BusinessHours.NOT_CLOSED);

    assertThat(times.first()).isEmpty();
    assertThat(times.on(LocalDate.of(2027, 1, 6))).isEmpty();
    assertThat(times.refusal(at("2027-01-06T10:00:00-05:00"))).contains(Refusal.SCHEDULING_OFF);
  }

  private static CateringTimes times(
      CateringRules rules, Map<LocalDate, Optional<OpeningWindow>> special, Instant closedUntil) {
    return new CateringTimes(NEW_YORK, rules, daily(), special, closedUntil, NOW);
  }

  private static CateringRules rules(int minNoticeDays, int daysAhead) {
    return new CateringRules(true, minNoticeDays, daysAhead, 120, BigDecimal.ZERO, null, null);
  }

  private static List<OpeningWindow> daily() {
    return Arrays.stream(DayOfWeek.values())
        .map(day -> new OpeningWindow(day, LocalTime.of(10, 0), LocalTime.of(12, 0)))
        .toList();
  }

  private static Instant at(String time) {
    return OffsetDateTime.parse(time).toInstant();
  }
}

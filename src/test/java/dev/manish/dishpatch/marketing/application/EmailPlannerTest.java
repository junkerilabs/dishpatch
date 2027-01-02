package dev.manish.dishpatch.marketing.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

/** Which days count (KAN-517). The picking itself is in {@code AutomaticEmailE2eIT}. */
class EmailPlannerTest {

  @Test
  void leapDay_isKeptOnFebruary28_inOtherYears() {
    MonthDay leap = MonthDay.of(2, 29);
    MonthDay before = MonthDay.of(2, 28);
    assertThat(EmailPlanner.birthdaysOn(LocalDate.of(2027, 2, 28)))
        .containsExactlyInAnyOrder(before, leap);
    assertThat(EmailPlanner.birthdaysOn(LocalDate.of(2028, 2, 28))).containsExactly(before);
    assertThat(EmailPlanner.birthdaysOn(LocalDate.of(2028, 2, 29))).containsExactly(leap);
    assertThat(EmailPlanner.birthdaysOn(LocalDate.of(2027, 3, 1)))
        .containsExactly(MonthDay.of(3, 1));
  }

  @Test
  void codeWorksAllDay_alsoWhenTheClocksChange() {
    ZoneId newYork = ZoneId.of("America/New_York");
    LocalDate clocksGoForward = LocalDate.of(2027, 3, 14);
    assertThat(OfferDays.startOf(clocksGoForward, newYork))
        .isEqualTo(Instant.parse("2027-03-14T05:00:00Z"));
    assertThat(OfferDays.endOf(clocksGoForward, newYork))
        .isEqualTo(Instant.parse("2027-03-15T03:59:59Z"));
  }
}

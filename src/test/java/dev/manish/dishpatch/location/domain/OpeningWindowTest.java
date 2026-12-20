package dev.manish.dishpatch.location.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.DayOfWeek;
import java.time.LocalTime;
import org.junit.jupiter.api.Test;

class OpeningWindowTest {

  @Test
  void new_sameOpenAndCloseTime_isRefused() {
    assertThatThrownBy(
            () -> new OpeningWindow(DayOfWeek.MONDAY, LocalTime.of(9, 0), LocalTime.of(9, 0)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void new_midnightToMidnight_isTheWholeDay() {
    OpeningWindow window =
        new OpeningWindow(DayOfWeek.MONDAY, LocalTime.MIDNIGHT, LocalTime.MIDNIGHT);

    assertThat(window.opensAt()).isEqualTo(window.closesAt());
  }

  @Test
  void new_closeBeforeOpen_isAllowedAsLateHours() {
    OpeningWindow window =
        new OpeningWindow(DayOfWeek.FRIDAY, LocalTime.of(18, 0), LocalTime.of(2, 0));

    assertThat(window.closesAt()).isBefore(window.opensAt());
  }

  @Test
  void new_missingDay_isRefused() {
    assertThatThrownBy(() -> new OpeningWindow(null, LocalTime.NOON, LocalTime.MIDNIGHT))
        .isInstanceOf(NullPointerException.class);
  }
}

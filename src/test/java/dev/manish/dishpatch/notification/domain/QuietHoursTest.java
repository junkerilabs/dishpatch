package dev.manish.dishpatch.notification.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class QuietHoursTest {

  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
  private static final LocalTime TEN_PM = LocalTime.of(22, 0);
  private static final LocalTime SEVEN_AM = LocalTime.of(7, 0);

  // New York is five hours behind UTC in January.
  @ParameterizedTest
  @CsvSource({
    "2027-01-05T02:59:59Z, false",
    "2027-01-05T03:00:00Z, true",
    "2027-01-05T09:00:00Z, true",
    "2027-01-05T11:59:59Z, true",
    "2027-01-05T12:00:00Z, false"
  })
  void overnightHours_runPastMidnight_onThePersonsClock(Instant moment, boolean quiet) {
    assertThat(new QuietHours(TEN_PM, SEVEN_AM, NEW_YORK).contain(moment)).isEqualTo(quiet);
  }

  @ParameterizedTest
  @CsvSource({
    "2027-01-05T11:59:59Z, false",
    "2027-01-05T12:00:00Z, true",
    "2027-01-06T02:59:59Z, true",
    "2027-01-06T03:00:00Z, false"
  })
  void daytimeHours_startAndEndOnOneDay(Instant moment, boolean quiet) {
    assertThat(new QuietHours(SEVEN_AM, TEN_PM, NEW_YORK).contain(moment)).isEqualTo(quiet);
  }

  @Test
  void equalTimes_areRefused_sinceTheyWouldMeanAlwaysOrNever() {
    assertThatIllegalArgumentException().isThrownBy(() -> new QuietHours(TEN_PM, TEN_PM, NEW_YORK));
  }
}

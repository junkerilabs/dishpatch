package dev.manish.dishpatch.reservation.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.reservation.domain.BookingRules;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ReservationSettingsRequestTest {

  private static final Validator VALIDATOR =
      Validation.buildDefaultValidatorFactory().getValidator();
  private static final List<SeatingHoursBody> HOURS =
      List.of(new SeatingHoursBody(DayOfWeek.FRIDAY, LocalTime.of(17, 0), LocalTime.of(21, 30)));

  @Test
  void validate_completeSettings_passes_andKeepsEveryValue() {
    ReservationSettingsRequest request =
        new ReservationSettingsRequest(true, HOURS, 30, 90, 2, 8, 40, 60, 14, null);

    assertThat(VALIDATOR.validate(request)).isEmpty();
    assertThat(request.rules()).isEqualTo(new BookingRules(true, 30, 90, 2, 8, 40, 60, 14));
  }

  @ParameterizedTest(name = "slot {0}, party {1} to {2}, limit {3}: {4}")
  @CsvSource({
    "20, 1, 8, 40, slotOffered",
    "30, 9, 8, 40, partyRangeInOrder",
    "30, 1, 8, 7, readyWhenEnabled",
  })
  void validate_valuesThatDoNotFitTogether_areRefused(
      int slot, int min, int max, int limit, String rule) {
    assertThat(
            refused(
                new ReservationSettingsRequest(true, HOURS, slot, 90, min, max, limit, 0, 1, null)))
        .containsExactly(rule);
  }

  @Test
  void validate_turningOnWithoutHours_isRefused_butStayingOffIsFine() {
    assertThat(
            refused(
                new ReservationSettingsRequest(true, List.of(), 30, 90, 1, 8, 40, 60, 14, null)))
        .containsExactly("readyWhenEnabled");
    assertThat(
            refused(
                new ReservationSettingsRequest(false, List.of(), 30, 90, 1, 8, 0, 60, 14, null)))
        .isEmpty();
  }

  @Test
  void validate_missingValues_areReportedOnce_notAsBrokenRules() {
    assertThat(
            refused(
                new ReservationSettingsRequest(
                    null, null, null, null, null, null, null, null, null, null)))
        .containsExactlyInAnyOrder(
            "enabled",
            "hours",
            "slotMinutes",
            "stayMinutes",
            "minPartySize",
            "maxPartySize",
            "guestLimit",
            "minNoticeMinutes",
            "maxDaysAhead");
  }

  private static List<String> refused(ReservationSettingsRequest request) {
    return VALIDATOR.validate(request).stream()
        .map(violation -> violation.getPropertyPath().toString())
        .toList();
  }
}

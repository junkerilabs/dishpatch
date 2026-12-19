package dev.manish.dishpatch.location.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LocationValuesTest {

  @Test
  void postalAddress_storesTheCountryCodeInUpperCase() {
    assertThat(new PostalAddress("1 Main St", null, "Austin", "TX", "78701", "us").countryCode())
        .isEqualTo("US");
  }

  @Test
  void locationSettings_missingParts_takeTheirDefaults() {
    LocationSettings settings = new LocationSettings(null, null, null, true);

    assertThat(settings.paymentMethods()).isEqualTo(LocationSettings.PaymentMethods.ONLINE_ONLY);
    assertThat(settings.tips()).isEqualTo(LocationSettings.Tips.DEFAULT);
    assertThat(settings.socialLinks()).isEqualTo(LocationSettings.SocialLinks.NONE);
  }

  @Test
  void tips_copyThePercentagesAndTreatNullAsNone() {
    List<Integer> percentages = new ArrayList<>(List.of(10));
    LocationSettings.Tips tips = new LocationSettings.Tips(true, percentages);
    percentages.add(20);

    assertThat(tips.percentages()).containsExactly(10);
    assertThat(new LocationSettings.Tips(false, null).percentages()).isEmpty();
  }

  @Test
  void orderingRules_missingAmount_isRefused() {
    assertThatThrownBy(() ->
            new OrderingRules(null, null, null, null, null, null, 30, null, null, 30, true, false))
        .isInstanceOf(NullPointerException.class);
  }

  @Test
  void specialHours_open_keepsTheWindowOnThatDate() {
    UUID locationId = UUID.randomUUID();
    SpecialHours hours =
        SpecialHours.open(
            locationId,
            LocalDate.of(2026, 12, 24),
            LocalTime.of(11, 0),
            LocalTime.of(15, 0),
            "Eve");

    assertThat(hours.getLocationId()).isEqualTo(locationId);
    assertThat(hours.window().orElseThrow().day()).isEqualTo(java.time.DayOfWeek.THURSDAY);
    assertThat(hours.getNote()).contains("Eve");
  }

  @Test
  void specialHours_openWithNoLength_isRefused() {
    assertThatThrownBy(() ->
            SpecialHours.open(
                UUID.randomUUID(),
                LocalDate.of(2026, 12, 24),
                LocalTime.NOON,
                LocalTime.NOON,
                null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void specialHours_closed_hasNoWindow() {
    SpecialHours hours = SpecialHours.closed(UUID.randomUUID(), LocalDate.of(2026, 12, 25), null);

    assertThat(hours.window()).isEmpty();
    assertThat(hours.getNote()).isEmpty();
  }
}

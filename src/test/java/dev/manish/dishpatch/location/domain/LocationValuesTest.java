package dev.manish.dishpatch.location.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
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
    LocationSettings settings = new LocationSettings(null, null, null, true, null);

    assertThat(settings.paymentMethods()).isEqualTo(LocationSettings.PaymentMethods.ONLINE_ONLY);
    assertThat(settings.tips()).isEqualTo(LocationSettings.Tips.DEFAULT);
    assertThat(settings.socialLinks()).isEqualTo(LocationSettings.SocialLinks.NONE);
    assertThat(settings.scheduledOrders())
        .isEqualTo(new LocationSettings.ScheduledOrders(false, 14));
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

  @Test
  void postalAddress_onOneLine_leavesOutMissingSecondLine() {
    assertThat(new PostalAddress("1 Main St", null, "Austin", "TX", "78701", "US").singleLine())
        .isEqualTo("1 Main St, Austin, TX 78701, US");
    assertThat(new PostalAddress("1 Main St", " ", "Austin", "TX", "78701", "US").singleLine())
        .isEqualTo("1 Main St, Austin, TX 78701, US");
    assertThat(
            new PostalAddress("1 Main St", "Suite 2", "Austin", "TX", "78701", "US").singleLine())
        .isEqualTo("1 Main St, Suite 2, Austin, TX 78701, US");
  }

  @Test
  void coordinates_offTheMap_areRefused() {
    for (double[] at : new double[][] {{91, 0}, {-91, 0}, {0, 181}, {0, -181}}) {
      assertThatThrownBy(() -> new Coordinates(at[0], at[1]))
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThat(new Coordinates(-90, 180).latitude()).isEqualTo(-90);
  }

  @Test
  void geocodedAddress_keepsItsAnswerForTheLifetimeOnly() {
    Instant at = Instant.parse("2026-12-01T00:00:00Z");
    GeocodedAddress found =
        new GeocodedAddress("1 main st", Optional.of(new Coordinates(1, 2)), at);
    GeocodedAddress nothing = new GeocodedAddress("nowhere", Optional.empty(), at);

    assertThat(found.getNormalizedAddress()).isEqualTo("1 main st");
    assertThat(found.getCoordinates()).contains(new Coordinates(1, 2));
    assertThat(nothing.getCoordinates()).isEmpty();
    assertThat(found.isFresh(at.plus(Duration.ofDays(29)), Duration.ofDays(30))).isTrue();
    assertThat(found.isFresh(at.plus(Duration.ofDays(30)), Duration.ofDays(30))).isFalse();
  }
}

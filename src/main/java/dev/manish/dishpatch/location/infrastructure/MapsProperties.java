package dev.manish.dishpatch.location.infrastructure;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Google Maps settings. Both keys are optional: without a server key address lookups answer 503,
 * and without a browser key the staff map has none to load.
 *
 * @param serverKey the key the server sends to the Geocoding API; never shown to anyone
 * @param browserKey the key the staff map loads in the browser, restricted by referrer in the
 *     Google Cloud console
 * @param storedAnswerLifetime how long a stored lookup is reused; Google's terms allow at most 30
 *     days
 * @param dailyTenantBudget the most Google lookups one restaurant may spend in a day (KAN-266);
 *     stored answers are free and do not count
 * @param dailyGlobalBudget the most Google lookups every restaurant together may spend in a day
 * @param dailyCallerBudget the most Google lookups one caller may spend at one restaurant in a day,
 *     so random addresses from one visitor cannot exhaust the restaurant's budget
 */
@Validated
@ConfigurationProperties("dishpatch.location.maps")
public record MapsProperties(
    String serverKey,
    String browserKey,
    @NotNull @DurationMin(minutes = 1) @DurationMax(days = 30) @DefaultValue("30d")
        Duration storedAnswerLifetime,
    @Positive @DefaultValue("1000") int dailyTenantBudget,
    @Positive @DefaultValue("10000") int dailyGlobalBudget,
    @Positive @DefaultValue("50") int dailyCallerBudget) {

  /**
   * Whether addresses can be looked up.
   *
   * @return true when a server key is set
   */
  public boolean canGeocode() {
    return serverKey != null && !serverKey.isBlank();
  }

  /** Keeps the server key out of logs. */
  @Override
  public String toString() {
    return "MapsProperties[canGeocode=%s, storedAnswerLifetime=%s]"
        .formatted(canGeocode(), storedAnswerLifetime);
  }
}

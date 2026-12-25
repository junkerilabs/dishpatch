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
 * @param dailyTenantBudget the most Google lookups the public delivery check may spend for one
 *     restaurant in a day (KAN-266); stored answers, checkout and staff lookups do not count
 * @param dailyGlobalBudget the most Google lookups the public delivery check may spend for every
 *     restaurant together in a day
 * @param dailyClientBudget the most Google lookups one client address may cause in a day, by any
 *     route, checkout included (KAN-167); stored answers do not count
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
    @Positive @DefaultValue("100") int dailyClientBudget) {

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

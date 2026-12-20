package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.location.infrastructure.SpecialHoursRepository;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the location use cases. */
@Configuration(proxyBeanMethods = false)
class LocationConfiguration {

  private static final Clock CLOCK = Clock.systemUTC();

  /**
   * The storefront's cached copies of locations.
   *
   * @param locations the location table
   * @param specialHours the special hours table
   * @return the cache
   */
  @Bean
  PublicLocationCache publicLocationCache(
      LocationRepository locations, SpecialHoursRepository specialHours) {
    return new PublicLocationCache(locations, specialHours, CLOCK);
  }

  /**
   * Public location reads with their open-now status.
   *
   * @param cache the cached copies
   * @return the use cases
   */
  @Bean
  PublicLocations publicLocations(PublicLocationCache cache) {
    return new PublicLocations(cache, CLOCK);
  }
}

package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.location.infrastructure.SpecialHoursRepository;
import java.time.Clock;
import org.springframework.context.ApplicationEventPublisher;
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
   * Staff location use cases.
   *
   * @param locations the location table
   * @param specialHours the special hours table
   * @param events publishes audit events
   * @return the use cases
   */
  @Bean
  LocationManagement locationManagement(
      LocationRepository locations,
      SpecialHoursRepository specialHours,
      ApplicationEventPublisher events) {
    return new LocationManagement(locations, specialHours, events, CLOCK);
  }

  /**
   * The rule method security checks for location-scoped endpoints, named {@code locationAccess}.
   *
   * @return the rule
   */
  @Bean(LocationAccess.NAME)
  LocationAccess locationAccess() {
    return new LocationAccess();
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

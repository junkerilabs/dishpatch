package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the location details other modules read. */
@Configuration(proxyBeanMethods = false)
class LocationProfilesConfiguration {

  /**
   * The lookup, as the location module's {@code LocationProfiles}.
   *
   * @param locations the location table
   * @return the lookup
   */
  @Bean
  LocationProfileLookup locationProfiles(LocationRepository locations) {
    return new LocationProfileLookup(locations);
  }
}

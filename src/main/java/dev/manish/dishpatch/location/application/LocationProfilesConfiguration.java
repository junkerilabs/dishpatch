package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.infrastructure.CateringSettingsRepository;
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

  /**
   * What the ordering modules ask a location before taking an order.
   *
   * @param locations the cached public location data
   * @param zones the delivery-zone checks
   * @param locationRows the locations themselves
   * @param catering when and what the locations cater
   * @param cateringSettings the locations' catering settings
   * @return the read API
   */
  @Bean
  LocationOrderingService locationOrdering(
      PublicLocationCache locations,
      DeliveryZones zones,
      LocationRepository locationRows,
      CateringSchedule catering,
      CateringSettingsRepository cateringSettings,
      AcceptedPayments payments) {
    return new LocationOrderingService(
        locations, zones, locationRows, catering, cateringSettings, payments);
  }
}

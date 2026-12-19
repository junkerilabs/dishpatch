package dev.manish.dishpatch.location.infrastructure;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.service.registry.ImportHttpServices;

/** Wires the Google Maps settings and the Geocoding API client. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MapsProperties.class)
@ImportHttpServices(group = "google-maps", types = GoogleGeocodingClient.class)
class MapsConfiguration {

  /**
   * The address lookup, with retries.
   *
   * @param client calls Google
   * @param properties the server key
   * @return the lookup
   */
  @Bean
  GoogleGeocoding googleGeocoding(GoogleGeocodingClient client, MapsProperties properties) {
    return new GoogleGeocoding(client, properties);
  }
}

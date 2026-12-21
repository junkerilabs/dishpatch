package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.shared.web.PublicClientKeys;
import java.util.Map;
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

  /**
   * The browser key for the storefront's client configuration, when one is set.
   *
   * @param properties the browser key
   * @return the key as {@code mapsBrowserKey}
   */
  @Bean
  PublicClientKeys mapsClientKeys(MapsProperties properties) {
    String key = properties.browserKey();
    Map<String, String> keys =
        key == null || key.isBlank() ? Map.of() : Map.of("mapsBrowserKey", key);
    return () -> keys;
  }
}

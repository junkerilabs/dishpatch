package dev.manish.dishpatch.location.infrastructure;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.GetExchange;

/**
 * Google's Geocoding API, as a Spring HTTP service client. The base URL and the connect and read
 * timeouts come from {@code spring.http.serviceclient.google-maps.*}.
 */
interface GoogleGeocodingClient {

  /**
   * Looks up an address.
   *
   * @param address the address on one line
   * @param key the server key
   * @return Google's answer
   */
  @GetExchange("/maps/api/geocode/json")
  Answer geocode(@RequestParam String address, @RequestParam String key);

  /**
   * The parts of Google's answer the lookup uses. Google sends more in every part, such as {@code
   * formatted_address}; the application's own JSON rule would refuse those.
   *
   * @param status {@code OK}, {@code ZERO_RESULTS} or why the request failed
   * @param results the matches, best first
   * @param errorMessage Google's explanation when the request failed
   */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Answer(
      String status, List<Result> results, @JsonProperty("error_message") String errorMessage) {

    /** Treats a missing list as empty. */
    public Answer {
      results = results == null ? List.of() : List.copyOf(results);
    }
  }

  /**
   * One match.
   *
   * @param geometry where it is
   */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Result(Geometry geometry) {}

  /**
   * A match's position.
   *
   * @param location the point
   */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Geometry(LatLng location) {}

  /**
   * A point in degrees.
   *
   * @param lat degrees north
   * @param lng degrees east
   */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record LatLng(double lat, double lng) {}
}

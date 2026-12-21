package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.domain.Coordinates;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

/**
 * Looks addresses up with Google's Geocoding API, retrying with backoff when Google is busy or
 * cannot be reached (ADR 0014). A lookup only reads, so repeating it is safe.
 *
 * <p>The server key travels in the query string, and Spring's I/O errors quote the URL, so no
 * exception from the client leaves this class: each becomes a {@link MapsUnavailableException} that
 * names only what went wrong.
 */
public class GoogleGeocoding {

  private static final Logger LOG = LoggerFactory.getLogger(GoogleGeocoding.class);

  /** Answers that mean Google is busy, which Google says may work on a later try. */
  private static final Set<String> TRY_AGAIN = Set.of("OVER_QUERY_LIMIT", "UNKNOWN_ERROR");

  private final GoogleGeocodingClient client;
  private final MapsProperties properties;

  /**
   * Creates the lookup.
   *
   * @param client calls Google
   * @param properties the server key
   */
  GoogleGeocoding(GoogleGeocodingClient client, MapsProperties properties) {
    this.client = client;
    this.properties = properties;
  }

  /**
   * Where an address is. Tried three times in all, waiting about 0.2 then 0.4 seconds, when Google
   * is busy, answers with a server error or cannot be reached.
   *
   * @param address the address on one line
   * @return the best match, or empty when Google found nothing
   * @throws MapsUnavailableException when Google refused the request or every try failed
   */
  @Retryable(
      includes = BusyException.class,
      maxRetries = 2,
      delay = 200,
      multiplier = 2,
      jitter = 50)
  public Optional<Coordinates> lookUp(String address) {
    GoogleGeocodingClient.Answer answer;
    try {
      answer = client.geocode(address, properties.serverKey());
    } catch (HttpServerErrorException e) {
      throw new BusyException("Google Maps answered %d".formatted(e.getStatusCode().value()));
    } catch (ResourceAccessException e) {
      // The message quotes the URL with the key, so it is dropped.
      throw new BusyException("Google Maps could not be reached");
    } catch (RestClientException e) {
      throw new MapsUnavailableException("Google Maps refused the request");
    }
    return switch (answer.status()) {
      case "OK" ->
          answer.results().stream()
              .findFirst()
              .map(found -> found.geometry().location())
              .map(at -> new Coordinates(at.lat(), at.lng()));
      case "ZERO_RESULTS" -> Optional.empty();
      case String status when TRY_AGAIN.contains(status) ->
          throw new BusyException("Google Maps answered %s".formatted(status));
      case null, default -> {
        LOG.warn("Google Maps refused a lookup: {} {}", answer.status(), redacted(answer));
        throw new MapsUnavailableException(
            "Google Maps refused the request: %s".formatted(answer.status()));
      }
    };
  }

  private String redacted(GoogleGeocodingClient.Answer answer) {
    String message = String.valueOf(answer.errorMessage());
    String key = properties.serverKey();
    return key == null || key.isBlank() ? message : message.replace(key, "[key]");
  }

  /** Google Maps could not answer a lookup. */
  public static class MapsUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong, without the key
     */
    public MapsUnavailableException(String message) {
      super(message);
    }
  }

  /** A failure that a later try may not have; the lookup retries it. */
  public static final class BusyException extends MapsUnavailableException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong, without the key
     */
    public BusyException(String message) {
      super(message);
    }
  }
}

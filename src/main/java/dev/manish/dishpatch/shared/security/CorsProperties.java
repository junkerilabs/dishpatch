package dev.manish.dishpatch.shared.security;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.List;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Which browser origins may call the API from another site.
 *
 * <p>Origins are exact: a scheme, a host in lower case (a name, an IPv4 address or a bracketed IPv6
 * address) and an optional port, with no path and no wildcard. Requests carry credentials (the
 * refresh-token cookie), and a wildcard with credentials would let any site act for a signed-in
 * user. With no origins configured, no other site can call the API from a browser.
 *
 * @param allowedOrigins the exact origins allowed, for example {@code https://app.example.com}
 * @param maxAge how long a browser may cache a preflight answer
 */
@Validated
@ConfigurationProperties("dishpatch.cors")
public record CorsProperties(
    @DefaultValue
        List<
                @Pattern(
                    regexp = "https?://([a-z0-9.-]+|\\[[0-9a-f:.]+\\])(:[0-9]{1,5})?",
                    message = "must be an exact origin such as https://app.example.com")
                String>
            allowedOrigins,
    @NotNull @DurationMin(seconds = 0) @DefaultValue("1h") Duration maxAge) {

  /** Highest TCP port number. */
  private static final int MAX_PORT = 65_535;

  /**
   * Keeps the list immutable once bound, and rejects an origin whose host or port cannot exist,
   * such as {@code http://[:::]} or port 99999, which the pattern alone lets through.
   */
  public CorsProperties {
    allowedOrigins = List.copyOf(allowedOrigins);
    allowedOrigins.forEach(CorsProperties::requireRealHostAndPort);
  }

  /**
   * Stops binding when the origin does not parse as a URI or has no real host or port.
   *
   * @param origin one configured origin
   * @throws IllegalArgumentException when the origin cannot exist
   */
  private static void requireRealHostAndPort(String origin) {
    URI uri;
    try {
      uri = new URI(origin);
    } catch (URISyntaxException e) {
      throw inexact(origin);
    }
    int port = uri.getPort();
    if (uri.getHost() == null || port == 0 || port > MAX_PORT) {
      throw inexact(origin);
    }
  }

  /**
   * The binding error for an origin that is not exact, naming the setting and the value.
   *
   * @param origin the rejected origin
   * @return the exception to throw
   */
  private static IllegalArgumentException inexact(String origin) {
    return new IllegalArgumentException(
        "dishpatch.cors.allowed-origins: '"
            + origin
            + "' must be an exact origin such as https://app.example.com");
  }
}

package dev.manish.dishpatch.shared.web;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.StringUtils;
import org.springframework.util.unit.DataSize;

/**
 * The largest request body the API reads.
 *
 * <p>One limit applies to every route. A route that genuinely needs a different one is listed by
 * name in {@code routes}, so every exception to the default is visible in the configuration.
 *
 * @param maxSize the limit for every route not listed in {@code routes}
 * @param routes routes with their own limit; the first matching pattern wins
 */
@ConfigurationProperties("dishpatch.http.request-body")
public record RequestBodyProperties(
    @DefaultValue("100KB") DataSize maxSize, @DefaultValue List<Route> routes) {

  /**
   * Checks the limits.
   *
   * @throws IllegalArgumentException if a limit is not positive
   */
  public RequestBodyProperties {
    requirePositive("dishpatch.http.request-body.max-size", maxSize);
    routes = List.copyOf(routes);
  }

  /**
   * A route with its own body limit.
   *
   * @param pattern the path pattern, in Spring MVC's syntax, such as {@code
   *     /api/v1/webhooks/payments}
   * @param maxSize the limit for requests to matching paths
   */
  public record Route(String pattern, DataSize maxSize) {

    /**
     * Checks the route.
     *
     * @throws IllegalArgumentException if the pattern is blank or the limit is not positive
     */
    public Route {
      if (!StringUtils.hasText(pattern)) {
        throw new IllegalArgumentException(
            "dishpatch.http.request-body.routes[].pattern must not be blank");
      }
      requirePositive("dishpatch.http.request-body.routes[" + pattern + "].max-size", maxSize);
    }
  }

  /**
   * Fails when a limit is missing or not above zero.
   *
   * @param property the property name, for the message
   * @param size the configured limit
   * @throws IllegalArgumentException if the limit is missing or not positive
   */
  private static void requirePositive(String property, @Nullable DataSize size) {
    if (size == null || size.toBytes() <= 0) {
      throw new IllegalArgumentException(property + " must be a positive size, such as 100KB");
    }
  }
}

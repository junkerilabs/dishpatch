package dev.manish.dishpatch.shared.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.RequestPath;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/** Works out the body limit for a request from {@link RequestBodyProperties}. */
final class RequestBodyLimits {

  /** The limit for routes with no entry of their own, in bytes. */
  private final long defaultBytes;

  /** The listed routes in configuration order, patterns parsed once. */
  private final List<RouteLimit> routes;

  /**
   * Creates the limits.
   *
   * @param properties the configured limits
   */
  RequestBodyLimits(RequestBodyProperties properties) {
    this.defaultBytes = properties.maxSize().toBytes();
    this.routes =
        properties.routes().stream()
            .map(route ->
                new RouteLimit(
                    PathPatternParser.defaultInstance.parse(route.pattern()),
                    route.maxSize().toBytes()))
            .toList();
  }

  /**
   * The limit for a request.
   *
   * @param request the request
   * @return the limit of the first listed route that matches its path, otherwise the default
   */
  long limitFor(HttpServletRequest request) {
    if (routes.isEmpty()) {
      return defaultBytes;
    }
    PathContainer path =
        RequestPath.parse(request.getRequestURI(), request.getContextPath())
            .pathWithinApplication();
    for (RouteLimit route : routes) {
      if (route.pattern().matches(path)) {
        return route.bytes();
      }
    }
    return defaultBytes;
  }

  /**
   * A listed route.
   *
   * @param pattern the parsed path pattern
   * @param bytes its limit in bytes
   */
  private record RouteLimit(PathPattern pattern, long bytes) {}
}

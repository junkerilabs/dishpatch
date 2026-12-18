package dev.manish.dishpatch.shared.web;

import dev.manish.dishpatch.shared.logging.CorrelationId;
import dev.manish.dishpatch.shared.logging.LogFields;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Gives every request a correlation id and writes one log line when it completes.
 *
 * <p>The id is the caller's {@code X-Request-Id} when it has the allowed form, otherwise a new one.
 * It is returned in the same header on every response and set in the MDC, so every log line of the
 * request carries it. The completion line has the method, the matched route (the pattern, not the
 * raw path, which can hold ids), the status and the duration. Bodies, query strings and headers are
 * never logged.
 *
 * <p>The filter runs first, before security, so rejected requests are correlated and logged too.
 */
public class RequestIdFilter extends OncePerRequestFilter {

  /** The header that carries the correlation id in both directions. */
  public static final String HEADER = "X-Request-Id";

  /** Request attribute holding the id, for code that has the request but not the MDC. */
  public static final String ATTRIBUTE = RequestIdFilter.class.getName() + ".requestId";

  private static final Logger LOG = LoggerFactory.getLogger(RequestIdFilter.class);

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    final long started = System.nanoTime();
    String supplied = request.getHeader(HEADER);
    String requestId = CorrelationId.isValid(supplied) ? supplied : CorrelationId.generate();
    MDC.put(LogFields.REQUEST_ID, requestId);
    request.setAttribute(ATTRIBUTE, requestId);
    response.setHeader(HEADER, requestId);
    try {
      chain.doFilter(request, response);
    } finally {
      logCompletion(request, response, (System.nanoTime() - started) / 1_000_000);
      MDC.remove(LogFields.REQUEST_ID);
    }
  }

  /**
   * Writes the one completion line each request gets, with its route template rather than the raw
   * path so ids and other personal values in the URL stay out of the log.
   *
   * @param request the finished request
   * @param response its response
   * @param durationMillis how long the request took
   */
  private static void logCompletion(
      HttpServletRequest request, HttpServletResponse response, long durationMillis) {
    if (!LOG.isInfoEnabled()) {
      return;
    }
    Object route = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
    LOG.atInfo()
        .addKeyValue("method", request.getMethod())
        .addKeyValue("route", route == null ? "unmatched" : route)
        .addKeyValue("status", response.getStatus())
        .addKeyValue("durationMs", durationMillis)
        .log("Request completed");
  }
}

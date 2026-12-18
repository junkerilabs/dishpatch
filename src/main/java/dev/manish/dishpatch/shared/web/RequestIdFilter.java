package dev.manish.dishpatch.shared.web;

import dev.manish.dishpatch.shared.logging.LogFields;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Gives every request a correlation id and writes one log line when it completes.
 *
 * <p>The id is the caller's {@code X-Request-Id} when it has the allowed form, otherwise a new one.
 * It is returned in the same header on every response and set in the MDC, so every log line of the
 * request carries it. The completion line has the method, the matched route (the pattern, not the
 * raw path, which can hold ids), the status, the duration and, once tenancy has resolved one, the
 * tenant. Bodies, query strings and headers are never logged.
 *
 * <p>The filter runs first, before security, so rejected requests are correlated and logged too.
 */
public class RequestIdFilter extends OncePerRequestFilter {

  /** The header that carries the correlation id in both directions. */
  public static final String HEADER = "X-Request-Id";

  /** Request attribute holding the id, for code that has the request but not the MDC. */
  public static final String ATTRIBUTE = RequestIdFilter.class.getName() + ".requestId";

  /**
   * What an incoming id may look like: 1 to 64 letters, digits, dots, dashes and underscores. The
   * limit keeps log lines and headers small and rules out characters that could forge log content.
   */
  private static final Pattern VALID_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

  private static final Logger LOG = LoggerFactory.getLogger(RequestIdFilter.class);

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    final long started = System.nanoTime();
    String supplied = request.getHeader(HEADER);
    String requestId =
        supplied != null && VALID_ID.matcher(supplied).matches()
            ? supplied
            : UUID.randomUUID().toString();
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
    LoggingEventBuilder line =
        LOG.atInfo()
            .addKeyValue("method", request.getMethod())
            .addKeyValue("route", route == null ? "unmatched" : route)
            .addKeyValue("status", response.getStatus())
            .addKeyValue("durationMs", durationMillis);
    // The tenant scope has closed by now, so the tenant comes from the request, not the MDC.
    Object tenantId = request.getAttribute(TenantContext.REQUEST_ATTRIBUTE);
    if (tenantId != null) {
      line = line.addKeyValue(LogFields.TENANT_ID, tenantId);
    }
    line.log("Request completed");
  }
}

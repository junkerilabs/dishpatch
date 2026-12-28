package dev.manish.dishpatch.shared.security;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent.Outcome;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.UriUtils;

/**
 * Writes what an operator does inside a restaurant to its audit log (KAN-350), whichever of its
 * endpoints they use: each guest's details they open or export, before the answer goes out, and
 * each change, with how it ended. It also asks for the reason that refunds, cancels, deletes and
 * exports need.
 *
 * <p>What a change did to money or an order's status is recorded by the change itself, in its own
 * transaction and under the operator's id; this adds the reason and the changes that record nothing
 * else.
 */
final class OperatorAccessAudit implements HandlerInterceptor {

  /**
   * Why the operator does this, as percent-encoded UTF-8, since a header can't carry every letter.
   */
  static final String REASON_HEADER = "X-Operator-Reason";

  /** The longest reason, decoded. */
  static final int MAX_REASON = 300;

  /** Keeps a target within the log's column, with what {@link StringUtils#truncate} adds. */
  private static final int MAX_TARGET = 200;

  private static final String VIEWED = "OPERATOR_ACCESS_VIEWED";
  private static final String CHANGED = "OPERATOR_ACCESS_CHANGED";

  private final ApplicationEventPublisher events;

  /**
   * Creates the interceptor.
   *
   * @param events where audit events are published
   */
  OperatorAccessAudit(ApplicationEventPublisher events) {
    this.events = events;
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    // A streamed answer, such as an export, comes by here again once it is written.
    if (request.getDispatcherType() == DispatcherType.ASYNC
        || !OperatorAccessRules.BY_OPERATOR.matches(request)) {
      return true;
    }
    Optional<String> reason = reason(request);
    if (reason.isEmpty() && OperatorAccessRules.REASON_REQUESTS.matches(request)) {
      throw new DomainException(
          SecurityErrorCode.OPERATOR_REASON_REQUIRED,
          "Say why in one line in the %s header.".formatted(REASON_HEADER));
    }
    if (OperatorAccessRules.GUEST_DETAIL_REQUESTS.matches(request)) {
      record(VIEWED, Outcome.SUCCESS, request, reason);
    }
    return true;
  }

  @Override
  public void afterCompletion(
      HttpServletRequest request,
      HttpServletResponse response,
      Object handler,
      @Nullable Exception failure) {
    if (HttpMethod.GET.matches(request.getMethod())
        || !OperatorAccessRules.BY_OPERATOR.matches(request)
        || OperatorAccessRules.HARMLESS_REQUESTS.matches(request)) {
      return;
    }
    boolean done = failure == null && response.getStatus() < HttpStatus.BAD_REQUEST.value();
    record(CHANGED, done ? Outcome.SUCCESS : Outcome.FAILURE, request, reason(request));
  }

  private void record(
      String action, Outcome outcome, HttpServletRequest request, Optional<String> reason) {
    String target = "%s %s".formatted(request.getMethod(), request.getRequestURI());
    events.publishEvent(
        new AuditEvent(action, outcome, null, "request", StringUtils.truncate(target, MAX_TARGET))
            .withDetail(reason.orElse(null)));
  }

  private static Optional<String> reason(HttpServletRequest request) {
    String header = request.getHeader(REASON_HEADER);
    if (header == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(UriUtils.decode(header, StandardCharsets.UTF_8).strip())
          .filter(reason -> !reason.isEmpty() && reason.length() <= MAX_REASON)
          .filter(reason -> reason.chars().noneMatch(Character::isISOControl));
    } catch (IllegalArgumentException notEncoded) {
      return Optional.empty();
    }
  }
}

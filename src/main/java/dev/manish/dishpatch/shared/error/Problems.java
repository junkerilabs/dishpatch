package dev.manish.dishpatch.shared.error;

import dev.manish.dishpatch.shared.logging.CorrelationId;
import dev.manish.dishpatch.shared.web.RequestIdFilter;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Optional;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

/**
 * Builds the problem details every error response carries.
 *
 * <p>Besides the RFC 9457 members, each problem has the stable {@code code} and the {@code
 * requestId} that the response's {@code X-Request-Id} header also carries, so a caller can quote it
 * when reporting the error.
 */
public final class Problems {

  /** Problem member holding the stable error code. */
  public static final String CODE = "code";

  /** Problem member listing each rejected value of a validation problem. */
  public static final String ERRORS = "errors";

  /** Problem member holding the request's correlation id. */
  public static final String REQUEST_ID = "requestId";

  /** Detail returned for every unexpected failure. The cause goes to the logs only. */
  public static final String GENERIC_DETAIL =
      "An unexpected error occurred. Quote the request id when reporting it.";

  private Problems() {}

  /**
   * Builds a problem for one request.
   *
   * @param code the error code
   * @param status the response status, normally {@code code.status()}
   * @param detail the explanation returned to the caller
   * @param request the failed request
   * @return the problem
   */
  public static ProblemDetail create(
      ErrorCode code, HttpStatusCode status, String detail, HttpServletRequest request) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    decorate(problem, code, request);
    return problem;
  }

  /**
   * Sets the type, title, instance, code and request id on a problem the framework built.
   *
   * @param problem the problem to complete
   * @param code the error code
   * @param request the failed request
   */
  public static void decorate(ProblemDetail problem, ErrorCode code, HttpServletRequest request) {
    problem.setType(code.type());
    problem.setTitle(code.title());
    problem.setInstance(instance(request));
    problem.setProperty(CODE, code.name());
    requestId(request).ifPresent(id -> problem.setProperty(REQUEST_ID, id));
  }

  /**
   * The path of the failed request. On an error dispatch that is the original path, not the error
   * page's.
   *
   * @param request the failed request
   * @return the path, or {@code null} if it is not a valid URI
   */
  private static URI instance(HttpServletRequest request) {
    Object original = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
    String path = original instanceof String uri ? uri : request.getRequestURI();
    try {
      return path == null ? null : URI.create(path);
    } catch (IllegalArgumentException invalid) {
      return null;
    }
  }

  /**
   * The request's correlation id. The request attribute outlives the filter, so it is still there
   * on an error dispatch after the logging context was cleared.
   *
   * @param request the failed request
   * @return the id, if the request has one
   */
  private static Optional<String> requestId(HttpServletRequest request) {
    if (request.getAttribute(RequestIdFilter.ATTRIBUTE) instanceof String id) {
      return Optional.of(id);
    }
    return CorrelationId.current();
  }
}

package dev.manish.dishpatch.shared.api;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.error.Problems;
import jakarta.servlet.http.HttpServletRequest;
import java.sql.SQLTransientConnectionException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Turns every exception a controller throws into an RFC 9457 problem.
 *
 * <p>{@link DomainException}s carry their own code and detail. Spring MVC's own exceptions (unknown
 * route, wrong method, unreadable body and so on) keep the status Spring chose and get the platform
 * code for it. Anything else is unexpected: it is logged with its stack trace and the caller gets a
 * generic 500 with the request id only. When the database has no free connection the caller gets
 * 503 with {@code Retry-After} instead, because trying again shortly will usually work.
 *
 * <p>Security exceptions are passed back to Spring Security, which decides between 401 and 403.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

  /** Seconds a caller is asked to wait before retrying a 503. */
  static final long RETRY_AFTER_SECONDS = 5;

  /** Detail for unknown routes; Spring's own wording mentions static resources. */
  static final String NOT_FOUND_DETAIL = "No endpoint matches this path.";

  /** Detail for a 503. */
  static final String UNAVAILABLE_DETAIL = "The service is busy. Try again shortly.";

  private static final Logger LOG = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  /**
   * Answers a domain exception with its own code and detail.
   *
   * @param exception the exception
   * @param request the failed request
   * @return the problem response
   */
  @ExceptionHandler(DomainException.class)
  @Nullable ResponseEntity<Object> handleDomainException(
      DomainException exception, WebRequest request) {
    ErrorCode code = exception.errorCode();
    if (code.status().is5xxServerError()) {
      LOG.error("Request failed with {}", code.name(), exception);
    }
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(code.status(), exception.getMessage());
    Problems.decorate(problem, code, servletRequest(request));
    return respond(exception, problem, new HttpHeaders(), code.status(), request);
  }

  /**
   * Hands security exceptions back to Spring Security's filter, which answers 401 for anonymous
   * callers and 403 for signed-in ones.
   *
   * @param exception the security exception
   */
  @ExceptionHandler({AccessDeniedException.class, AuthenticationException.class})
  void rethrowSecurityException(RuntimeException exception) {
    throw exception;
  }

  /**
   * Answers any exception nothing else handled.
   *
   * @param exception the exception
   * @param request the failed request
   * @return a generic 500, or 503 when the database has no free connection
   */
  @ExceptionHandler(Exception.class)
  @Nullable ResponseEntity<Object> handleUnexpected(Exception exception, WebRequest request) {
    HttpStatus status =
        isConnectionUnavailable(exception)
            ? HttpStatus.SERVICE_UNAVAILABLE
            : HttpStatus.INTERNAL_SERVER_ERROR;
    return handleExceptionInternal(exception, null, new HttpHeaders(), status, request);
  }

  /**
   * Completes the problem Spring MVC built for one of its own exceptions, or the generic one for an
   * unexpected exception. Server errors never return the framework's or the exception's wording.
   *
   * @param exception the exception being answered
   * @param body the problem Spring built, if any
   * @param headers headers Spring asked for, such as {@code Allow} on a 405
   * @param statusCode the status Spring chose
   * @param request the failed request
   * @return the response, or {@code null} if the response was already committed
   */
  @Override
  protected @Nullable ResponseEntity<Object> handleExceptionInternal(
      Exception exception,
      @Nullable Object body,
      HttpHeaders headers,
      HttpStatusCode statusCode,
      WebRequest request) {
    PlatformErrorCode code = PlatformErrorCode.forStatus(statusCode);
    ProblemDetail problem =
        body instanceof ProblemDetail framework ? framework : ProblemDetail.forStatus(statusCode);
    if (code == PlatformErrorCode.SERVICE_UNAVAILABLE) {
      LOG.warn("Request could not be served: {}", exception.toString());
      problem = ProblemDetail.forStatusAndDetail(statusCode, UNAVAILABLE_DETAIL);
    } else if (statusCode.is5xxServerError()) {
      LOG.error("Request failed unexpectedly", exception);
      problem = ProblemDetail.forStatusAndDetail(statusCode, Problems.GENERIC_DETAIL);
    } else if (code == PlatformErrorCode.NOT_FOUND) {
      problem.setDetail(NOT_FOUND_DETAIL);
    }
    Problems.decorate(problem, code, servletRequest(request));
    return respond(exception, problem, headers, statusCode, request);
  }

  /**
   * Builds the response, adding {@code Retry-After} to a 503.
   *
   * @param exception the exception being answered
   * @param problem the body
   * @param headers headers the framework asked for, such as {@code Allow} on a 405
   * @param statusCode the status
   * @param request the failed request
   * @return the response, or {@code null} if the response was already committed
   */
  private @Nullable ResponseEntity<Object> respond(
      Exception exception,
      ProblemDetail problem,
      HttpHeaders headers,
      HttpStatusCode statusCode,
      WebRequest request) {
    HttpHeaders responseHeaders = new HttpHeaders();
    responseHeaders.addAll(headers);
    if (statusCode.value() == HttpStatus.SERVICE_UNAVAILABLE.value()) {
      responseHeaders.set(HttpHeaders.RETRY_AFTER, Long.toString(RETRY_AFTER_SECONDS));
    }
    return super.handleExceptionInternal(exception, problem, responseHeaders, statusCode, request);
  }

  /**
   * Whether the failure is a timeout waiting for a database connection from the pool.
   *
   * @param exception the failure
   * @return {@code true} if a {@link SQLTransientConnectionException} is in the cause chain
   */
  private static boolean isConnectionUnavailable(Throwable exception) {
    for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
      if (cause instanceof SQLTransientConnectionException) {
        return true;
      }
    }
    return false;
  }

  /**
   * The servlet request behind Spring's request wrapper.
   *
   * @param request the wrapper
   * @return the servlet request
   */
  private static HttpServletRequest servletRequest(WebRequest request) {
    if (request instanceof ServletWebRequest servletWebRequest) {
      return servletWebRequest.getRequest();
    }
    throw new IllegalStateException("The global exception handler only serves servlet requests");
  }
}

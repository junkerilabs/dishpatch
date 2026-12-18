package dev.manish.dishpatch.shared.web;

import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.logging.LogFields;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Turns every exception that leaves a controller into an RFC 9457 problem document.
 *
 * <p>Spring's {@link ResponseEntityExceptionHandler} already maps the framework's own exceptions
 * (404 no handler, 405, 406, 415, 400 binding and conversion) and every {@link
 * org.springframework.web.ErrorResponse}, which includes {@link
 * dev.manish.dishpatch.shared.error.DomainException} and {@code ResponseStatusException}. This
 * class only adds the members ADR 0012 requires on every problem ({@code code}, a {@code type} from
 * the code, and {@code requestId}) and the generic 500 for anything unexpected.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

  /** Problem property that carries the correlation id of the request. */
  static final String REQUEST_ID = "requestId";

  private static final Logger LOG = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  /**
   * Answers any exception nothing else handles with a generic 500. The exception and its stack
   * trace go to the log; the response carries only the correlation id.
   *
   * @param exception the unexpected exception
   * @param request the current request
   * @return the 500 problem response
   */
  @ExceptionHandler(Exception.class)
  ResponseEntity<Object> handleUnexpected(Exception exception, WebRequest request) {
    LOG.error("Unexpected error", exception);
    PlatformErrorCode code = PlatformErrorCode.INTERNAL_ERROR;
    return handleExceptionInternal(
        exception,
        code.toProblem(
            "The request could not be completed. Quote the requestId when reporting it."),
        new HttpHeaders(),
        code.status(),
        request);
  }

  @Override
  protected ResponseEntity<Object> handleExceptionInternal(
      Exception exception,
      Object body,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    ResponseEntity<Object> response =
        super.handleExceptionInternal(exception, body, headers, status, request);
    if (response != null && response.getBody() instanceof ProblemDetail problem) {
      completeProblem(problem, response.getStatusCode(), request);
    }
    return response;
  }

  /**
   * Adds the members every problem carries: the code, the path as {@code instance} and the request
   * id. A framework problem has no code yet, so it gets the platform code for its status, with that
   * code's type and title.
   */
  private static void completeProblem(
      ProblemDetail problem, HttpStatusCode status, WebRequest request) {
    if (problem.getProperties() == null
        || !problem.getProperties().containsKey(ErrorCode.PROPERTY)) {
      PlatformErrorCode code = PlatformErrorCode.forStatus(status);
      ProblemDetail coded = code.toProblem(problem.getDetail());
      problem.setType(coded.getType());
      problem.setTitle(coded.getTitle());
      problem.setProperty(ErrorCode.PROPERTY, code.name());
    }
    if (problem.getInstance() == null && request instanceof ServletWebRequest servletRequest) {
      problem.setInstance(URI.create(servletRequest.getRequest().getRequestURI()));
    }
    String requestId = MDC.get(LogFields.REQUEST_ID);
    if (requestId != null) {
      problem.setProperty(REQUEST_ID, requestId);
    }
  }
}

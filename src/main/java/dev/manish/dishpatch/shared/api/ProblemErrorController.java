package dev.manish.dishpatch.shared.api;

import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.error.Problems;
import dev.manish.dishpatch.shared.logging.LogFields;
import dev.manish.dishpatch.shared.web.RequestIdFilter;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * The error page, so failures outside Spring MVC also answer with problem details.
 *
 * <p>The servlet container forwards here when a filter throws or something calls {@code sendError}.
 * It replaces Spring Boot's default error controller, whose JSON has a different shape. Requests
 * sent to the error path directly are not error dispatches and are refused by security.
 */
@Controller
@RequestMapping("${server.error.path:${error.path:/error}}")
public class ProblemErrorController implements ErrorController {

  private static final Logger LOG = LoggerFactory.getLogger(ProblemErrorController.class);

  /**
   * Answers an error dispatch.
   *
   * @param request the error dispatch, carrying the original status and exception
   * @return the problem response
   */
  @RequestMapping
  ResponseEntity<ProblemDetail> error(HttpServletRequest request) {
    HttpStatus status = statusOf(request);
    PlatformErrorCode code = PlatformErrorCode.forStatus(status);
    String detail;
    if (status.is5xxServerError()) {
      logFailure(request);
      detail = Problems.GENERIC_DETAIL;
    } else if (code == PlatformErrorCode.NOT_FOUND) {
      detail = GlobalExceptionHandler.NOT_FOUND_DETAIL;
    } else {
      detail = "The request was rejected with status " + status.value() + ".";
    }
    return ResponseEntity.status(status).body(Problems.create(code, status, detail, request));
  }

  /**
   * The status the container recorded for the failure.
   *
   * @param request the error dispatch
   * @return the recorded status, or 500 if there is none or it is not a known status
   */
  private static HttpStatus statusOf(HttpServletRequest request) {
    if (request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) instanceof Integer code) {
      HttpStatus status = HttpStatus.resolve(code);
      if (status != null) {
        return status;
      }
    }
    return HttpStatus.INTERNAL_SERVER_ERROR;
  }

  /**
   * Logs the failure with the request id. The request filter has already cleared the logging
   * context by the time the container forwards here, so the id is added to the line explicitly.
   *
   * @param request the error dispatch
   */
  private static void logFailure(HttpServletRequest request) {
    Object exception = request.getAttribute(RequestDispatcher.ERROR_EXCEPTION);
    LOG.atError()
        .addKeyValue(LogFields.REQUEST_ID, request.getAttribute(RequestIdFilter.ATTRIBUTE))
        .setCause(exception instanceof Throwable cause ? cause : null)
        .log("Request failed outside the controllers");
  }
}

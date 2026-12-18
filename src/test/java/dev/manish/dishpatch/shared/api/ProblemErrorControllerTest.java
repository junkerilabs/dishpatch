package dev.manish.dishpatch.shared.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.error.Problems;
import dev.manish.dishpatch.shared.web.RequestIdFilter;
import jakarta.servlet.RequestDispatcher;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

@ExtendWith(OutputCaptureExtension.class)
class ProblemErrorControllerTest {

  private final ProblemErrorController controller = new ProblemErrorController();

  @Test
  void error_serverFailure_returnsGenericProblemAndLogsCause(CapturedOutput output) {
    MockHttpServletRequest request = errorDispatch(500);
    request.setAttribute(
        RequestDispatcher.ERROR_EXCEPTION, new IllegalStateException("filter-failure-secret"));
    request.setAttribute(RequestIdFilter.ATTRIBUTE, "req-1");

    ResponseEntity<ProblemDetail> response = controller.error(request);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    ProblemDetail problem = response.getBody();
    assertThat(problem).isNotNull();
    assertThat(problem.getDetail()).isEqualTo(Problems.GENERIC_DETAIL);
    assertThat(problem.getInstance()).isEqualTo(URI.create("/api/v1/orders"));
    assertThat(problem.getProperties())
        .containsEntry(Problems.CODE, "INTERNAL_ERROR")
        .containsEntry(Problems.REQUEST_ID, "req-1");
    assertThat(output).contains("filter-failure-secret", "req-1");
  }

  @Test
  void error_notFound_returnsNotFoundProblem() {
    ResponseEntity<ProblemDetail> response = controller.error(errorDispatch(404));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().getDetail()).isEqualTo(GlobalExceptionHandler.NOT_FOUND_DETAIL);
    assertThat(response.getBody().getProperties()).containsEntry(Problems.CODE, "NOT_FOUND");
  }

  @Test
  void error_otherClientError_namesTheStatusOnly() {
    ResponseEntity<ProblemDetail> response = controller.error(errorDispatch(403));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().getDetail())
        .isEqualTo("The request was rejected with status 403.");
    assertThat(response.getBody().getProperties()).containsEntry(Problems.CODE, "ACCESS_DENIED");
  }

  @Test
  void error_withoutStatus_treatsItAsServerError() {
    ResponseEntity<ProblemDetail> response = controller.error(new MockHttpServletRequest());

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
  }

  @Test
  void error_unknownStatusValue_treatsItAsServerError() {
    ResponseEntity<ProblemDetail> response = controller.error(errorDispatch(599));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
  }

  @Test
  void error_unparsablePath_leavesInstanceOut() {
    MockHttpServletRequest request = errorDispatch(400);
    request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/not a uri");

    ResponseEntity<ProblemDetail> response = controller.error(request);

    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().getInstance()).isNull();
    assertThat(response.getBody().getProperties())
        .containsEntry(Problems.CODE, "MALFORMED_REQUEST");
  }

  private static MockHttpServletRequest errorDispatch(int status) {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/error");
    request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, status);
    request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/api/v1/orders");
    return request;
  }
}

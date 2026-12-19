package dev.manish.dishpatch.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.shared.error.ErrorCode;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.validation.ObjectError;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;

/**
 * The cases of {@link GlobalExceptionHandler} that no request through MockMvc produces:
 * object-level binding errors, errors without codes, and responses the framework cannot or does not
 * build as a problem.
 */
class ProblemCompletionTest {

  private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

  @Test
  void invalidValue_objectErrorWithoutCodes_hasNoFieldAndTheGenericCode() {
    GlobalExceptionHandler.InvalidValue value =
        GlobalExceptionHandler.InvalidValue.of(new ObjectError("order", "Pick a pickup time."));

    assertThat(value)
        .isEqualTo(new GlobalExceptionHandler.InvalidValue("", "Invalid", "Pick a pickup time."));
  }

  @Test
  void invalidValue_emptyCodes_getTheGenericCode() {
    ObjectError error = new ObjectError("order", new String[0], null, "Pick a pickup time.");

    assertThat(GlobalExceptionHandler.InvalidValue.of("pickupAt", error).code())
        .isEqualTo("Invalid");
  }

  @Test
  void responseAlreadyCommitted_isLeftAlone() {
    MockHttpServletResponse response = new MockHttpServletResponse();
    response.setCommitted(true);

    ResponseEntity<Object> result =
        handle(
            ProblemDetail.forStatus(HttpStatus.NOT_FOUND),
            new ServletWebRequest(new MockHttpServletRequest("GET", "/x"), response));

    assertThat(result).isNull();
  }

  @Test
  void plainBody_isReturnedUnchanged() {
    ResponseEntity<Object> result = handle("plain text", servletRequest("/x"));

    assertThat(result.getBody()).isEqualTo("plain text");
  }

  @Test
  void problemWithOtherPropertiesButNoCode_getsThePlatformCodeForItsStatus() {
    ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
    problem.setProperty("hint", "check the id");

    handle(problem, servletRequest("/api/v1/menu/1"));

    assertThat(problem.getProperties())
        .containsEntry(ErrorCode.PROPERTY, "NOT_FOUND")
        .containsEntry("hint", "check the id");
  }

  @Test
  void problemWithItsOwnInstance_keepsIt() {
    ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
    problem.setInstance(URI.create("/orders/42"));

    handle(problem, servletRequest("/api/v1/orders/42"));

    assertThat(problem.getInstance()).hasToString("/orders/42");
  }

  @Test
  void nonServletRequest_addsNoInstance() {
    ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.NOT_FOUND);

    handle(problem, mock(WebRequest.class));

    assertThat(problem.getInstance()).isNull();
    assertThat(problem.getProperties()).containsEntry(ErrorCode.PROPERTY, "NOT_FOUND");
  }

  private ResponseEntity<Object> handle(Object body, WebRequest request) {
    return handler.handleExceptionInternal(
        new IllegalStateException("test"), body, new HttpHeaders(), HttpStatus.NOT_FOUND, request);
  }

  private static ServletWebRequest servletRequest(String path) {
    return new ServletWebRequest(
        new MockHttpServletRequest("GET", path), new MockHttpServletResponse());
  }
}

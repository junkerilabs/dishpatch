package dev.manish.dishpatch.shared.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.Problems;
import dev.manish.dishpatch.shared.paging.InvalidPageRequestException;
import dev.manish.dishpatch.shared.web.RequestIdFilter;
import java.io.Serial;
import java.sql.SQLTransientConnectionException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.server.ResponseStatusException;

@WebMvcTest(
    controllers = GlobalExceptionHandlerTest.ProbeController.class,
    excludeAutoConfiguration = UserDetailsServiceAutoConfiguration.class)
@AutoConfigureMockMvc(addFilters = false)
@Import(GlobalExceptionHandlerTest.ProbeController.class)
@ExtendWith(OutputCaptureExtension.class)
class GlobalExceptionHandlerTest {

  private static final String SECRET = "probe-failure-secret";

  @Autowired private MockMvc mockMvc;

  @Test
  void domainException_moduleCode_returnsItsProblem() throws Exception {
    mockMvc
        .perform(get("/probe/domain").requestAttr(RequestIdFilter.ATTRIBUTE, "req-123"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("/problems/probe-refused"))
        .andExpect(jsonPath("$.title").value("Probe refused"))
        .andExpect(jsonPath("$.status").value(422))
        .andExpect(jsonPath("$.detail").value("The probe was refused."))
        .andExpect(jsonPath("$.instance").value("/probe/domain"))
        .andExpect(jsonPath("$.code").value("PROBE_REFUSED"))
        .andExpect(jsonPath("$.requestId").value("req-123"));
  }

  @Test
  void domainException_serverErrorCode_returnsItsDetailAndLogsTheCause(CapturedOutput output)
      throws Exception {
    MvcResult result =
        mockMvc
            .perform(get("/probe/supplier"))
            .andExpect(status().isBadGateway())
            .andExpect(jsonPath("$.code").value("PROBE_SUPPLIER_DOWN"))
            .andExpect(jsonPath("$.detail").value("The supplier did not answer."))
            .andReturn();

    assertThat(result.getResponse().getContentAsString()).doesNotContain(SECRET);
    assertThat(output).contains(SECRET, "PROBE_SUPPLIER_DOWN");
  }

  @Test
  void invalidPageRequest_returnsBadRequestWithParameterInDetail() throws Exception {
    mockMvc
        .perform(get("/probe/paging"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_PAGE_REQUEST"))
        .andExpect(jsonPath("$.type").value("/problems/invalid-page-request"))
        .andExpect(jsonPath("$.detail").value("Invalid query parameter 'limit': must be a number"));
  }

  @Test
  void unknownRoute_returnsNotFoundWithoutFrameworkWording() throws Exception {
    mockMvc
        .perform(get("/probe/nowhere"))
        .andExpect(status().isNotFound())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(jsonPath("$.detail").value(GlobalExceptionHandler.NOT_FOUND_DETAIL))
        .andExpect(jsonPath("$.instance").value("/probe/nowhere"));
  }

  @Test
  void unsupportedMethod_returnsMethodNotAllowedWithAllowHeader() throws Exception {
    mockMvc
        .perform(post("/probe/domain"))
        .andExpect(status().isMethodNotAllowed())
        .andExpect(header().string(HttpHeaders.ALLOW, "GET"))
        .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"))
        .andExpect(jsonPath("$.type").value("/problems/method-not-allowed"));
  }

  @Test
  void unsupportedContentType_returnsUnsupportedMediaType() throws Exception {
    mockMvc
        .perform(post("/probe/body").contentType(MediaType.TEXT_PLAIN).content("text"))
        .andExpect(status().isUnsupportedMediaType())
        .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
  }

  @Test
  void unacceptableMediaType_returnsNotAcceptableAsProblemJson() throws Exception {
    mockMvc
        .perform(get("/probe/json").accept(MediaType.APPLICATION_XML))
        .andExpect(status().isNotAcceptable())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("NOT_ACCEPTABLE"));
  }

  @Test
  void malformedBody_returnsMalformedRequest() throws Exception {
    mockMvc
        .perform(post("/probe/body").contentType(MediaType.APPLICATION_JSON).content("{"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
  }

  @Test
  void missingParameter_returnsValidationProblemNamingIt() throws Exception {
    mockMvc
        .perform(get("/probe/param"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.type").value("/problems/validation-failed"))
        .andExpect(jsonPath("$.errors[0].field").value("count"))
        .andExpect(jsonPath("$.errors[0].code").value("NotNull"));
  }

  @Test
  void uploadTooLarge_returnsPayloadTooLarge() throws Exception {
    mockMvc
        .perform(get("/probe/too-large"))
        .andExpect(status().isContentTooLarge())
        .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
  }

  @Test
  void otherClientError_keepsStatusWithRejectedCode() throws Exception {
    mockMvc
        .perform(get("/probe/conflict"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.status").value(409))
        .andExpect(jsonPath("$.code").value("REQUEST_REJECTED"));
  }

  @Test
  void unexpectedException_returnsGenericProblemAndLogsStackTrace(CapturedOutput output)
      throws Exception {
    MvcResult result =
        mockMvc
            .perform(get("/probe/boom").requestAttr(RequestIdFilter.ATTRIBUTE, "req-500"))
            .andExpect(status().isInternalServerError())
            .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
            .andExpect(jsonPath("$.title").value("Internal server error"))
            .andExpect(jsonPath("$.detail").value(Problems.GENERIC_DETAIL))
            .andExpect(jsonPath("$.requestId").value("req-500"))
            .andReturn();

    String body = result.getResponse().getContentAsString();
    assertThat(body).doesNotContain(SECRET, "IllegalStateException", "at dev.");
    assertThat(output).contains(SECRET, "IllegalStateException", "ProbeController");
  }

  @Test
  void frameworkServerError_returnsGenericProblem() throws Exception {
    MvcResult result =
        mockMvc
            .perform(get("/probe/path/7"))
            .andExpect(status().isInternalServerError())
            .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
            .andExpect(jsonPath("$.detail").value(Problems.GENERIC_DETAIL))
            .andReturn();

    assertThat(result.getResponse().getContentAsString()).doesNotContain("other");
  }

  @Test
  void noFreeDatabaseConnection_returnsServiceUnavailableWithRetryAfter() throws Exception {
    MvcResult result =
        mockMvc
            .perform(get("/probe/pool"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(header().string(HttpHeaders.RETRY_AFTER, "5"))
            .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"))
            .andExpect(jsonPath("$.detail").value(GlobalExceptionHandler.UNAVAILABLE_DETAIL))
            .andReturn();

    assertThat(result.getResponse().getContentAsString()).doesNotContain("pool timeout");
  }

  @Test
  void asyncTimeout_returnsServiceUnavailableWithRetryAfter() throws Exception {
    mockMvc
        .perform(get("/probe/timeout"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string(HttpHeaders.RETRY_AFTER, "5"))
        .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
  }

  @Test
  void accessDenied_isLeftToSpringSecurity() {
    assertThatThrownBy(() -> mockMvc.perform(get("/probe/denied")))
        .hasRootCauseInstanceOf(AccessDeniedException.class);
  }

  /** A module's own error codes, as a business module would declare them. */
  enum ProbeErrorCode implements ErrorCode {
    PROBE_REFUSED(HttpStatus.UNPROCESSABLE_CONTENT, "Probe refused"),
    PROBE_SUPPLIER_DOWN(HttpStatus.BAD_GATEWAY, "Probe supplier unavailable");

    private final HttpStatus status;
    private final String title;

    ProbeErrorCode(HttpStatus status, String title) {
      this.status = status;
      this.title = title;
    }

    @Override
    public HttpStatus status() {
      return status;
    }

    @Override
    public String title() {
      return title;
    }
  }

  /** A domain exception, as a business module would declare it. */
  static final class ProbeRefusedException extends DomainException {

    @Serial private static final long serialVersionUID = 1L;

    ProbeRefusedException() {
      super(ProbeErrorCode.PROBE_REFUSED, "The probe was refused.");
    }
  }

  /** A domain exception for a failed call to another system, with the failure as its cause. */
  static final class ProbeSupplierDownException extends DomainException {

    @Serial private static final long serialVersionUID = 1L;

    ProbeSupplierDownException(Throwable cause) {
      super(ProbeErrorCode.PROBE_SUPPLIER_DOWN, "The supplier did not answer.", cause);
    }
  }

  /** Endpoints that fail in each way the handler must answer. */
  @RestController
  static class ProbeController {

    @GetMapping("/probe/domain")
    String domain() {
      throw new ProbeRefusedException();
    }

    @GetMapping("/probe/supplier")
    String supplier() {
      throw new ProbeSupplierDownException(new IllegalStateException(SECRET));
    }

    @GetMapping("/probe/paging")
    String paging() {
      throw new InvalidPageRequestException("limit", "must be a number");
    }

    @PostMapping(value = "/probe/body", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> body(@RequestBody Map<String, Object> body) {
      return body;
    }

    @GetMapping(value = "/probe/json", produces = MediaType.APPLICATION_JSON_VALUE)
    Map<String, String> json() {
      return Map.of("ok", "yes");
    }

    @GetMapping("/probe/param")
    String param(@RequestParam int count) {
      return Integer.toString(count);
    }

    @GetMapping("/probe/too-large")
    String tooLarge() {
      throw new MaxUploadSizeExceededException(1024);
    }

    @GetMapping("/probe/conflict")
    String conflict() {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Already there");
    }

    @GetMapping("/probe/boom")
    String boom() {
      throw new IllegalStateException(SECRET);
    }

    @GetMapping("/probe/path/{id}")
    String path(@PathVariable("other") String other) {
      return other;
    }

    @GetMapping("/probe/pool")
    String pool() {
      throw new CannotCreateTransactionException(
          "Could not open a connection", new SQLTransientConnectionException("pool timeout"));
    }

    @GetMapping("/probe/timeout")
    String timeout() {
      throw new AsyncRequestTimeoutException();
    }

    @GetMapping("/probe/denied")
    String denied() {
      throw new AccessDeniedException("Not yours");
    }
  }
}

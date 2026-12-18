package dev.manish.dishpatch.shared.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.shared.error.ProblemResponseWriter;
import dev.manish.dishpatch.shared.web.RequestBodyLimitFilter;
import dev.manish.dishpatch.shared.web.RequestBodyProperties;
import dev.manish.dishpatch.shared.webhook.WebhookSignatures;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.StreamUtils;
import org.springframework.util.unit.DataSize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

/**
 * Body limits through Spring MVC: the filter, the JSON and byte readers, and the exception handler,
 * including bodies that declare no length and so are only caught while they are read.
 */
@WebMvcTest(
    controllers = BodyLimitProblemsTest.ProbeController.class,
    excludeAutoConfiguration = UserDetailsServiceAutoConfiguration.class)
@Import(BodyLimitProblemsTest.ProbeController.class)
class BodyLimitProblemsTest {

  private static final String UNDECLARED = "X-Test-Undeclared-Length";
  private static final byte[] SECRET = "whsec_probe".getBytes(StandardCharsets.UTF_8);
  private static final int LIMIT = 64;
  private static final int WEBHOOK_LIMIT = 1024;

  @Autowired private WebApplicationContext context;
  @Autowired private JsonMapper jsonMapper;

  private MockMvc mockMvc;

  @BeforeEach
  void buildMockMvc() {
    RequestBodyProperties properties =
        new RequestBodyProperties(
            DataSize.ofBytes(LIMIT),
            List.of(
                new RequestBodyProperties.Route(
                    "/probe/webhook", DataSize.ofBytes(WEBHOOK_LIMIT))));
    mockMvc =
        MockMvcBuilders.webAppContextSetup(context)
            .addFilters(
                hideDeclaredLength(),
                new RequestBodyLimitFilter(properties, new ProblemResponseWriter(jsonMapper)))
            .build();
  }

  @Test
  void declaredBodyOverLimit_isRefusedWithProblem() throws Exception {
    mockMvc
        .perform(json("/probe/note", note(LIMIT)))
        .andExpect(status().isContentTooLarge())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"))
        .andExpect(jsonPath("$.type").value("/problems/payload-too-large"))
        .andExpect(
            jsonPath("$.detail")
                .value("The request body is larger than the 64-byte limit for this endpoint."));
  }

  @Test
  void undeclaredJsonBodyOverLimit_isRefusedWhileJacksonReadsIt() throws Exception {
    mockMvc
        .perform(json("/probe/note", note(LIMIT)).header(UNDECLARED, "true"))
        .andExpect(status().isContentTooLarge())
        .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
  }

  @Test
  void bodyUnderLimit_reachesTheController() throws Exception {
    mockMvc
        .perform(json("/probe/note", note(8)).header(UNDECLARED, "true"))
        .andExpect(status().isOk())
        .andExpect(content().string("8"));
  }

  @Test
  void malformedBodyUnderLimit_isStillReportedAsMalformed() throws Exception {
    mockMvc
        .perform(json("/probe/note", "{\"text\":").header(UNDECLARED, "true"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
  }

  @Test
  void streamReadDirectly_overLimit_isRefusedWithProblem() throws Exception {
    mockMvc
        .perform(
            post("/probe/stream")
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .content(new byte[LIMIT + 1])
                .header(UNDECLARED, "true"))
        .andExpect(status().isContentTooLarge())
        .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
  }

  @Test
  void webhook_receivesTheExactBytesAndVerifiesTheirSignature() throws Exception {
    byte[] sent =
        "{ \"id\" : \"evt_1\",\n  \"note\": \"café line\\nbreak\" }  "
            .getBytes(StandardCharsets.UTF_8);

    mockMvc
        .perform(webhook(sent, WebhookSignatures.hmacSha256Hex(SECRET, sent)))
        .andExpect(status().isNoContent());
  }

  @Test
  void webhook_withTamperedBody_isRejectedBySignature() throws Exception {
    byte[] signed = "{\"amount\":1250}".getBytes(StandardCharsets.UTF_8);
    byte[] sent = "{\"amount\":9999}".getBytes(StandardCharsets.UTF_8);

    mockMvc
        .perform(webhook(sent, WebhookSignatures.hmacSha256Hex(SECRET, signed)))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void webhook_getsItsRouteLimitAboveTheDefault() throws Exception {
    byte[] sent = new byte[WEBHOOK_LIMIT];

    mockMvc
        .perform(webhook(sent, WebhookSignatures.hmacSha256Hex(SECRET, sent)))
        .andExpect(status().isNoContent());
  }

  @Test
  void webhook_undeclaredBodyOverItsLimit_isRefusedWhileRead() throws Exception {
    byte[] sent = new byte[WEBHOOK_LIMIT + 1];

    mockMvc
        .perform(webhook(sent, "00").header(UNDECLARED, "true"))
        .andExpect(status().isContentTooLarge())
        .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("1024-byte")));
  }

  private static MockHttpServletRequestBuilder json(String path, String body) {
    return post(path).contentType(MediaType.APPLICATION_JSON).content(body);
  }

  private static MockHttpServletRequestBuilder webhook(byte[] body, String signature) {
    return post("/probe/webhook")
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .header(ProbeController.SIGNATURE, signature);
  }

  /** A JSON body whose text has the given length. */
  private static String note(int length) {
    return "{\"text\":\"" + "a".repeat(length) + "\"}";
  }

  /** Hides the body's length when asked, so the request looks like a chunked upload. */
  private static Filter hideDeclaredLength() {
    return (request, response, chain) -> {
      HttpServletRequest http = (HttpServletRequest) request;
      if (http.getHeader(UNDECLARED) == null) {
        chain.doFilter(request, response);
        return;
      }
      chain.doFilter(
          new HttpServletRequestWrapper(http) {
            @Override
            public long getContentLengthLong() {
              return -1;
            }

            @Override
            public int getContentLength() {
              return -1;
            }

            @Override
            public @Nullable String getHeader(String name) {
              return "Content-Length".equalsIgnoreCase(name) ? null : super.getHeader(name);
            }
          },
          response);
    };
  }

  @RestController
  static class ProbeController {

    static final String SIGNATURE = "X-Probe-Signature";

    @PostMapping("/probe/note")
    int note(@RequestBody Note note) {
      return note.text().length();
    }

    @PostMapping("/probe/stream")
    int stream(HttpServletRequest request) throws IOException {
      return StreamUtils.copyToByteArray(request.getInputStream()).length;
    }

    @PostMapping("/probe/webhook")
    ResponseEntity<Void> webhook(
        @RequestBody byte[] body, @RequestHeader(SIGNATURE) String signature) {
      HttpStatus status =
          WebhookSignatures.hmacSha256Matches(SECRET, body, signature)
              ? HttpStatus.NO_CONTENT
              : HttpStatus.UNAUTHORIZED;
      return ResponseEntity.status(status).build();
    }

    record Note(@Size(max = 200) String text) {}
  }
}

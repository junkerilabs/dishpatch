package dev.manish.dishpatch.shared.error;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.server.ServletServerHttpResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes a problem straight to the response, for code that runs outside Spring MVC, such as the
 * security filters.
 *
 * <p>It writes the body itself instead of calling {@code sendError}, so the response does not go
 * through the container's error page.
 */
public final class ProblemResponseWriter {

  /** Serialises problems the same way Spring MVC does, members flattened into the object. */
  private final JacksonJsonHttpMessageConverter converter;

  /**
   * Creates a writer that uses the application's JSON settings.
   *
   * @param jsonMapper the application's JSON mapper
   */
  public ProblemResponseWriter(JsonMapper jsonMapper) {
    this.converter = new JacksonJsonHttpMessageConverter(jsonMapper.rebuild());
  }

  /**
   * Writes a problem with the code's status.
   *
   * @param request the failed request
   * @param response the response to write
   * @param code the error code
   * @param detail the explanation returned to the caller
   * @throws IOException if the response cannot be written
   */
  public void write(
      HttpServletRequest request, HttpServletResponse response, ErrorCode code, String detail)
      throws IOException {
    ProblemDetail problem = Problems.create(code, code.status(), detail, request);
    ServletServerHttpResponse output = new ServletServerHttpResponse(response);
    output.setStatusCode(code.status());
    converter.write(problem, MediaType.APPLICATION_PROBLEM_JSON, output);
    output.flush();
  }
}

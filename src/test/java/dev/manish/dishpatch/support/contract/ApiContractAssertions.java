package dev.manish.dishpatch.support.contract;

import dev.manish.dishpatch.support.contract.OpenApiResponseValidator.ObservedResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * MockMvc matchers that check responses against the API contract.
 *
 * <p>Every MockMvc test already checks its {@code /api} responses against the committed contract
 * through {@link ContractCheckAutoConfiguration}. Use {@link #conformsTo} to check against another
 * document, and {@link #notInPublishedContract} for a request that is not part of the contract on
 * purpose.
 */
public final class ApiContractAssertions {

  /** Path prefix of the operations the contract covers. */
  public static final String API_PREFIX = "/api/";

  /** Request attribute that turns the automatic contract check off for one request. */
  static final String SKIP_ATTRIBUTE = ApiContractAssertions.class.getName() + ".skip";

  private ApiContractAssertions() {}

  /**
   * Checks the response against the committed contract.
   *
   * @return the matcher
   */
  public static ResultMatcher conformsToContract() {
    return conformsTo(OpenApiResponseValidator.committedContract());
  }

  /**
   * Checks the response against the given document.
   *
   * @param validator the document to check against
   * @return the matcher
   */
  public static ResultMatcher conformsTo(OpenApiResponseValidator validator) {
    return result -> {
      List<String> violations = validator.violations(observe(result));
      if (!violations.isEmpty()) {
        throw new AssertionError(
            "Response does not match the API contract:\n  " + String.join("\n  ", violations));
      }
    };
  }

  /**
   * Marks a request whose path is not in the published contract on purpose, such as a test-only
   * controller or an unknown path, so the automatic check skips it. Check it against its own
   * document with {@link #conformsTo} where one exists.
   *
   * @return the request post-processor
   */
  public static RequestPostProcessor notInPublishedContract() {
    return request -> {
      request.setAttribute(SKIP_ATTRIBUTE, true);
      return request;
    };
  }

  /**
   * The check every MockMvc request runs: requests under {@code /api} must match the committed
   * contract unless {@link #notInPublishedContract} marked them.
   *
   * @return the matcher
   */
  static ResultMatcher apiResponsesConformToContract() {
    return result -> {
      HttpServletRequest request = result.getRequest();
      if (path(request).startsWith(API_PREFIX) && request.getAttribute(SKIP_ATTRIBUTE) == null) {
        conformsToContract().match(result);
      }
    };
  }

  private static ObservedResponse observe(MvcResult result) throws Exception {
    HttpServletRequest request = result.getRequest();
    MockHttpServletResponse response = result.getResponse();
    return new ObservedResponse(
        request.getMethod(),
        path(request),
        response.getStatus(),
        response.getContentType(),
        response::getHeader,
        response.getContentAsString(StandardCharsets.UTF_8));
  }

  private static String path(HttpServletRequest request) {
    return request.getRequestURI().substring(request.getContextPath().length());
  }
}

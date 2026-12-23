package dev.manish.dishpatch.shared.security;

import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.logging.LogFields;
import dev.manish.dishpatch.shared.web.GlobalExceptionHandler;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorityAuthorizationDecision;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.authorization.FactorAuthorizationDecision;
import org.springframework.security.authorization.RequiredFactorError;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import tools.jackson.databind.json.JsonMapper;

/**
 * Answers the 401, 403 and 429 that the security filters decide with the same problem document as
 * {@link GlobalExceptionHandler}. Security refuses these requests in its filters, before Spring
 * MVC, so the advice cannot write them.
 *
 * <p>Spring's bearer-token handlers still set the status and the {@code WWW-Authenticate}
 * challenge; this class only adds the body.
 */
final class SecurityProblems {

  private final JacksonJsonHttpMessageConverter converter;

  /**
   * Writes problems with the application's JSON settings.
   *
   * @param jsonMapper the application's JSON mapper
   */
  SecurityProblems(JsonMapper jsonMapper) {
    // The builder constructor adds Spring's ProblemDetail mix-in, which writes extra members such
    // as code and requestId at the top level, as Spring MVC does.
    this.converter = new JacksonJsonHttpMessageConverter(jsonMapper.rebuild());
  }

  /**
   * The answer to a request without a valid access token.
   *
   * @return an entry point that sends 401 with the bearer challenge and a problem document
   */
  AuthenticationEntryPoint authenticationEntryPoint() {
    BearerTokenAuthenticationEntryPoint challenge = new BearerTokenAuthenticationEntryPoint();
    return (request, response, exception) -> {
      challenge.commence(request, response, exception);
      write(
          request,
          response,
          SecurityErrorCode.UNAUTHENTICATED,
          "Sign in, or send a valid access token, to use this resource.");
    };
  }

  /**
   * The answer to a signed-in caller who lacks the role for a request.
   *
   * @return a handler that sends 403 with a problem document
   */
  AccessDeniedHandler accessDeniedHandler() {
    BearerTokenAccessDeniedHandler challenge = new BearerTokenAccessDeniedHandler();
    return (request, response, exception) -> {
      challenge.handle(request, response, exception);
      if (codeTooOld(exception)) {
        write(
            request,
            response,
            SecurityErrorCode.STEP_UP_REQUIRED,
            "Enter a fresh code from your authenticator app, then try again.");
        return;
      }
      if (emailNotVerified(exception)) {
        write(
            request,
            response,
            SecurityErrorCode.EMAIL_NOT_VERIFIED,
            "Confirm your email address first; we sent you a link.");
        return;
      }
      write(
          request,
          response,
          PlatformErrorCode.ACCESS_DENIED,
          "You do not have permission to perform this action.");
    };
  }

  /**
   * Whether the refusal was only for an authenticator code entered too long ago, so the operator
   * can step up and retry rather than being told they lack permission (KAN-242).
   */
  private static boolean codeTooOld(AccessDeniedException exception) {
    return exception instanceof AuthorizationDeniedException denied
        && denied.getAuthorizationResult() instanceof FactorAuthorizationDecision factors
        && !factors.getFactorErrors().isEmpty()
        && factors.getFactorErrors().stream().allMatch(RequiredFactorError::isExpired);
  }

  /**
   * Whether the refusal was only for an unverified email, so the caller is told to confirm it
   * rather than that they lack permission (KAN-241). A rule that also needs a role checks the role
   * first, so a staff account is still told it lacks permission.
   */
  private static boolean emailNotVerified(AccessDeniedException exception) {
    return exception instanceof AuthorizationDeniedException denied
        && denied.getAuthorizationResult() instanceof AuthorityAuthorizationDecision authorities
        && authorities.getAuthorities().stream()
            .anyMatch(authority ->
                AccessTokenConfiguration.EMAIL_VERIFIED_AUTHORITY.equals(authority.getAuthority()));
  }

  /**
   * Writes the 429 for a request that a rate limit refused. The caller sets {@code Retry-After}.
   *
   * @param request the refused request
   * @param response the response to write
   * @throws IOException if the response cannot be written
   */
  void tooManyRequests(HttpServletRequest request, HttpServletResponse response)
      throws IOException {
    write(
        request,
        response,
        SecurityErrorCode.RATE_LIMITED,
        "Too many requests. Try again after the time in the Retry-After header.");
  }

  /**
   * Writes the problem for a code with the request path and the request id, as the advice does.
   *
   * @param request the refused request
   * @param response the response to write
   * @param code the error code
   * @param detail what went wrong, for people to read
   * @throws IOException if the response cannot be written
   */
  private void write(
      HttpServletRequest request, HttpServletResponse response, ErrorCode code, String detail)
      throws IOException {
    ProblemDetail problem = code.toProblem(detail);
    problem.setInstance(URI.create(request.getRequestURI()));
    String requestId = MDC.get(LogFields.REQUEST_ID);
    if (requestId != null) {
      problem.setProperty(GlobalExceptionHandler.REQUEST_ID, requestId);
    }
    response.setStatus(code.status().value());
    converter.write(
        problem, MediaType.APPLICATION_PROBLEM_JSON, new ServletServerHttpResponse(response));
  }
}

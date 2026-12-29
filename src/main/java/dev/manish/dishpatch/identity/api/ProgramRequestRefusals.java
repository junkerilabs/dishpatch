package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.ProgramRequests;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.http.converter.OAuth2ErrorHttpMessageConverter;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.util.StringUtils;

/**
 * Answers a program's request that can't go on to the approval page (KAN-372). The program hears of
 * it only at an address it registered; otherwise the answer stays here, so a made-up address never
 * gets the person's browser.
 */
final class ProgramRequestRefusals implements AuthenticationFailureHandler {

  private final ProgramRequests requests;
  private final OAuth2ErrorHttpMessageConverter errors = new OAuth2ErrorHttpMessageConverter();

  /**
   * Creates the handler.
   *
   * @param requests writes answers to programs
   */
  ProgramRequestRefusals(ProgramRequests requests) {
    this.requests = requests;
  }

  @Override
  public void onAuthenticationFailure(
      HttpServletRequest request, HttpServletResponse response, AuthenticationException refusal)
      throws IOException {
    OAuth2Error error = ((OAuth2AuthenticationException) refusal).getError();
    // Spring Security leaves the address out when it is the address that is wrong.
    OAuth2AuthorizationCodeRequestAuthenticationToken asked =
        refusal instanceof OAuth2AuthorizationCodeRequestAuthenticationException known
            ? known.getAuthorizationCodeRequestAuthentication()
            : null;
    if (asked != null && StringUtils.hasText(asked.getRedirectUri())) {
      response.sendRedirect(
          requests.answer(
              asked.getRedirectUri(),
              asked.getState(),
              OAuth2ParameterNames.ERROR,
              error.getErrorCode()));
      return;
    }
    ServletServerHttpResponse answer = new ServletServerHttpResponse(response);
    answer.setStatusCode(HttpStatus.BAD_REQUEST);
    errors.write(error, null, answer);
  }
}

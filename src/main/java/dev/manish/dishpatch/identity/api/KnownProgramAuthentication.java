package dev.manish.dishpatch.identity.api;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.web.authentication.AuthenticationConverter;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Accepts a program that has no secret where it refreshes or revokes (KAN-372). Spring Security
 * knows such a program only by the proof key it sends with a code. For these two the refresh token
 * itself is the proof: it works once, only for the program it was given to, and only its holder can
 * send it.
 */
final class KnownProgramAuthentication implements AuthenticationConverter, AuthenticationProvider {

  private final RegisteredClientRepository programs;
  private final RequestMatcher revocation;

  /**
   * Creates it.
   *
   * @param programs the registered programs
   * @param revocation where programs revoke a token
   */
  KnownProgramAuthentication(RegisteredClientRepository programs, RequestMatcher revocation) {
    this.programs = programs;
    this.revocation = revocation;
  }

  @Override
  public Authentication convert(HttpServletRequest request) {
    boolean refreshes =
        AuthorizationGrantType.REFRESH_TOKEN
            .getValue()
            .equals(only(request, OAuth2ParameterNames.GRANT_TYPE));
    if (!refreshes && !revocation.matches(request)) {
      return null;
    }
    String clientId = only(request, OAuth2ParameterNames.CLIENT_ID);
    if (clientId == null || clientId.isBlank()) {
      throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_CLIENT);
    }
    return new KnownProgram(clientId);
  }

  /**
   * A parameter that was sent once. A second one, in the address or the body, could make this class
   * and the server read different requests.
   */
  private static @Nullable String only(HttpServletRequest request, String name) {
    String[] values = request.getParameterValues(name);
    return values != null && values.length == 1 ? values[0] : null;
  }

  @Override
  public Authentication authenticate(Authentication authentication) {
    RegisteredClient program = programs.findByClientId(authentication.getName());
    if (program == null) {
      throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_CLIENT);
    }
    return new OAuth2ClientAuthenticationToken(program, ClientAuthenticationMethod.NONE, null);
  }

  @Override
  public boolean supports(Class<?> authentication) {
    return KnownProgram.class.isAssignableFrom(authentication);
  }

  /** A program that says who it is. */
  private static final class KnownProgram extends OAuth2ClientAuthenticationToken {

    private static final long serialVersionUID = 1L;

    KnownProgram(String clientId) {
      super(clientId, ClientAuthenticationMethod.NONE, null, Map.of());
    }
  }
}

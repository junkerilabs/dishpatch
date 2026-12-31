package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.IssuedAccessToken;
import dev.manish.dishpatch.shared.security.ProgramAccessGrant;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationGrantAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

/**
 * The tokens an outside program gets (KAN-372): an access token for the one address it asked for,
 * and the next refresh token. Spring's generator gives a program without a secret no refresh token,
 * which the MCP specification allows as long as each is used once.
 */
public class ProgramTokens implements OAuth2TokenGenerator<OAuth2Token> {

  private final AccessTokenIssuer accessTokens;
  private final Clock clock;

  /**
   * Creates the generator.
   *
   * @param accessTokens signs the access tokens
   * @param clock the time tokens are given out
   */
  public ProgramTokens(AccessTokenIssuer accessTokens, Clock clock) {
    this.accessTokens = accessTokens;
    this.clock = clock;
  }

  @Override
  public OAuth2Token generate(OAuth2TokenContext context) {
    OAuth2Authorization session = context.getAuthorization();
    UUID tenantId = session.getAttribute(ProgramAuthorizations.TENANT);
    String resource = session.getAttribute(ProgramAuthorizations.RESOURCE);
    requireSameResource(context.getAuthorizationGrant(), resource);
    Instant now = clock.instant();
    if (OAuth2TokenType.REFRESH_TOKEN.equals(context.getTokenType())) {
      Instant unused = now.plus(ProgramAccessProperties.REFRESH_TOKEN_TIME_TO_LIVE);
      Instant sessionEnds = session.getAttribute(ProgramAuthorizations.ENDS_AT);
      return new OAuth2RefreshToken(
          startOf(session, tenantId).newRefreshToken(),
          now,
          unused.isBefore(sessionEnds) ? unused : sessionEnds);
    }
    IssuedAccessToken token =
        accessTokens.issueForProgram(
            new ProgramAccessGrant(
                UUID.fromString(session.getPrincipalName()),
                tenantId,
                context.getRegisteredClient().getClientId(),
                UUID.fromString(session.getId()),
                resource,
                context.getAuthorizedScopes().stream().sorted().toList(),
                ProgramAccessProperties.ACCESS_TOKEN_TIME_TO_LIVE));
    return new OAuth2AccessToken(
        OAuth2AccessToken.TokenType.BEARER,
        token.value(),
        now,
        token.expiresAt(),
        context.getAuthorizedScopes());
  }

  /** The refresh token this one replaces, or the session itself for its first. */
  private static ProgramToken startOf(OAuth2Authorization session, UUID tenantId) {
    OAuth2Authorization.Token<OAuth2RefreshToken> replaced = session.getRefreshToken();
    return replaced == null
        ? ProgramToken.ofSession(tenantId, UUID.fromString(session.getId()))
        : ProgramToken.read(replaced.getToken().getTokenValue()).orElseThrow();
  }

  /** A program may name the resource again when it asks for tokens, but not another one. */
  private static void requireSameResource(Object grant, String resource) {
    if (grant instanceof OAuth2AuthorizationGrantAuthenticationToken request) {
      Map<String, Object> parameters = request.getAdditionalParameters();
      Object asked = parameters.get(ProgramAuthorizations.RESOURCE);
      if (asked != null && !resource.equals(asked)) {
        throw new OAuth2AuthenticationException(ProgramRequests.INVALID_TARGET);
      }
    }
  }
}

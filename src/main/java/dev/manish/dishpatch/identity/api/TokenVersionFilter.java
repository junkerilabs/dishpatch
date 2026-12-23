package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.TokenVersions;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Refuses an access token whose account changed since it was issued (KAN-249): demotion, disable
 * and password change raise the account's token version, and this filter compares the version the
 * token names with the account's current one on every authenticated API request. Owner-only and
 * other sensitive routes therefore lose the old access at once, not at token expiry.
 *
 * <p>Tokens without a version claim pass: the operator password-step token (which opens only the
 * second step and is checked there) and tokens issued before this change, which expire within
 * minutes. It runs after the tenant filter and the tenant-match filter, so the bound tenant is the
 * token's own. A tenant token on a request with no tenant bound also passes: those routes are the
 * operator API, health, docs and webhooks, where the tenant token grants nothing and method
 * security or the webhook signature decides, and there is no bound tenant to check the account
 * against. Operator tokens are checked on every request, tenant bound or not.
 */
class TokenVersionFilter extends OncePerRequestFilter {

  private final TokenVersions versions;
  private final HandlerExceptionResolver exceptionResolver;

  /**
   * Creates the filter.
   *
   * @param versions rechecks a token against its account
   * @param exceptionResolver Spring MVC's exception handling, which writes problem documents
   */
  TokenVersionFilter(TokenVersions versions, HandlerExceptionResolver exceptionResolver) {
    this.versions = versions;
    this.exceptionResolver = exceptionResolver;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    if (caller instanceof JwtAuthenticationToken token && !isCurrent(token.getToken())) {
      DomainException refusal =
          new DomainException(IdentityErrorCode.INVALID_CREDENTIALS, "Sign in again to continue.");
      if (exceptionResolver.resolveException(request, response, null, refusal) == null) {
        throw refusal;
      }
      return;
    }
    chain.doFilter(request, response);
  }

  private boolean isCurrent(Jwt token) {
    Object claim = token.getClaims().get(AccessTokenIssuer.TOKEN_VERSION_CLAIM);
    if (!(claim instanceof Number version)) {
      return true;
    }
    UUID subject;
    try {
      subject = UUID.fromString(token.getSubject());
    } catch (RuntimeException e) {
      return false;
    }
    boolean tenantToken = token.getClaims().containsKey(AccessTokenIssuer.TENANT_CLAIM);
    if (tenantToken) {
      return TenantContext.current().isEmpty()
          || versions.isCurrentForUser(subject, version.longValue());
    }
    return versions.isCurrentForOperator(subject, version.longValue());
  }
}

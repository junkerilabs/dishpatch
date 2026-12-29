package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.TokenVersions;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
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
 * minutes. The token of an operator inside a restaurant is checked against their session there as
 * well (KAN-349), and a paired device's against its pairing (KAN-362). It runs after the tenant
 * filter and the tenant-match filter, so the bound tenant is the token's own.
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
      // Session expired, not a wrong password: the client refreshes or signs in again (KAN-249).
      response.setHeader(
          HttpHeaders.WWW_AUTHENTICATE,
          "Bearer error=\"invalid_token\", error_description=\"The access was changed\"");
      DomainException refusal = refusal(token.getToken());
      if (exceptionResolver.resolveException(request, response, null, refusal) == null) {
        throw refusal;
      }
      return;
    }
    chain.doFilter(request, response);
  }

  /** Someone who entered their PIN on a device is signed out with it (KAN-363). */
  private boolean isDevicePaired(Jwt token) {
    String device = token.getClaimAsString(AccessTokenIssuer.DEVICE_CLAIM);
    return device == null || versions.isPaired(UUID.fromString(device));
  }

  private static DomainException refusal(Jwt token) {
    if (TokenAudience.OPERATOR_ACCESS.isFor(token)) {
      return new DomainException(
          IdentityErrorCode.OPERATOR_ACCESS_ENDED,
          "Your access to this restaurant ended. Start it again in the console.");
    }
    if (TokenAudience.DEVICE.isFor(token)) {
      return new DomainException(
          IdentityErrorCode.DEVICE_NOT_PAIRED, "This device was unpaired. Pair it again.");
    }
    return new DomainException(
        IdentityErrorCode.ACCESS_TOKEN_OUTDATED, "Your access changed. Sign in again.");
  }

  private boolean isCurrent(Jwt token) {
    if (TokenAudience.OPERATOR_ACCESS.isFor(token)) {
      return versions.isCurrentInsideRestaurant(token);
    }
    if (TokenAudience.DEVICE.isFor(token)) {
      return TenantContext.current().isEmpty()
          || versions.isPaired(UUID.fromString(token.getSubject()));
    }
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
      // Webhooks, health and the API description bind no tenant, and a tenant token grants nothing
      // there, so it is not rechecked. Where a tenant is bound, the tenant-match filter has already
      // made sure it is the token's own.
      return TenantContext.current().isEmpty()
          || (versions.isCurrentForUser(subject, version.longValue()) && isDevicePaired(token));
    }
    return versions.isCurrentForOperator(subject, version.longValue());
  }
}

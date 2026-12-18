package dev.manish.dishpatch.shared.security;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.tenancy.TenancyErrorCode;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Refuses a signed-in request whose access token belongs to a different tenant from the one the
 * request names, so a token from one restaurant can never act on another.
 *
 * <p>It runs after the tenant filter, which binds the tenant named by the {@code X-Tenant} header
 * or the host to {@link TenantContext}. Requests with no tenant bound (the operator API, health,
 * docs) and anonymous requests pass through; method security decides those. The refusal is a {@code
 * TENANT_MISMATCH} problem written by Spring MVC's exception handling, like the tenant filter's own
 * refusals.
 */
class TenantMatchFilter extends OncePerRequestFilter {

  private final HandlerExceptionResolver exceptionResolver;

  /**
   * Creates the filter.
   *
   * @param exceptionResolver Spring MVC's exception handling, which writes problem documents
   */
  TenantMatchFilter(HandlerExceptionResolver exceptionResolver) {
    this.exceptionResolver = exceptionResolver;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Optional<UUID> requested = TenantContext.current();
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    if (requested.isPresent()
        && caller instanceof JwtAuthenticationToken token
        && !requested.get().toString().equals(tokenTenant(token))) {
      DomainException refusal =
          new DomainException(
              TenancyErrorCode.TENANT_MISMATCH,
              "Your sign-in belongs to a different restaurant from the one this request names.");
      if (exceptionResolver.resolveException(request, response, null, refusal) == null) {
        throw refusal;
      }
      return;
    }
    chain.doFilter(request, response);
  }

  /**
   * The tenant the token was issued for.
   *
   * @param token the verified access token
   * @return the token's tenant claim, or {@code null} for a token without one, which then never
   *     matches a tenant
   */
  private static String tokenTenant(JwtAuthenticationToken token) {
    Object tenant = token.getToken().getClaims().get(AccessTokenIssuer.TENANT_CLAIM);
    return Objects.toString(tenant, null);
  }
}

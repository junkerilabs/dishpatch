package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.TenantResolver;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.util.UrlPathHelper;

/**
 * Requires a known, active tenant on every tenant API request and binds it to {@link TenantContext}
 * until the response is written.
 *
 * <p>It filters {@code /api/} paths except the operator API under {@code /api/v1/platform/}, which
 * names its tenant in the path, and the lookup that tells an app which tenant to name (KAN-364).
 * Health checks, API docs and provider webhooks live outside {@code /api/} and are not filtered
 * (ADR 0012). A refusal, or a failed lookup such as an unavailable database, is passed to the MVC
 * exception handling, so the caller gets the same problem document as any other error. The resolved
 * tenant is also left on the request under {@link TenantContext#REQUEST_ATTRIBUTE} for the
 * completion log line.
 */
public class TenantFilter extends OncePerRequestFilter {

  /** The header that names the tenant by its slug. */
  public static final String HEADER = "X-Tenant";

  private static final String API = "/api/";
  private static final String PLATFORM_API = "/api/v1/platform/";
  private static final String LOOKUP = RestaurantLookupController.PATH;

  private final TenantResolver resolver;
  private final HandlerExceptionResolver exceptionResolver;

  /**
   * Creates the filter.
   *
   * @param resolver finds the tenant a request names
   * @param exceptionResolver writes a refusal as a problem document
   */
  public TenantFilter(TenantResolver resolver, HandlerExceptionResolver exceptionResolver) {
    this.resolver = resolver;
    this.exceptionResolver = exceptionResolver;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    // Decoded and without path parameters, the same path the MVC handler mapping matches.
    String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
    return !path.startsWith(API) || path.startsWith(PLATFORM_API) || path.equals(LOOKUP);
  }

  // The scope variable is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    UUID tenantId;
    try {
      tenantId = resolver.resolve(request.getHeader(HEADER), request.getServerName());
    } catch (RuntimeException failed) {
      // A refusal (DomainException) or a failed lookup; both become a problem document.
      if (exceptionResolver.resolveException(request, response, null, failed) == null) {
        throw failed;
      }
      return;
    }
    request.setAttribute(TenantContext.REQUEST_ATTRIBUTE, tenantId);
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      chain.doFilter(request, response);
    }
  }
}

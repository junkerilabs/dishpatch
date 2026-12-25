package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.TenantLifecycle;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Freezes an archived tenant for operators too: every change under its path is refused until it is
 * reactivated, and reads still work (KAN-276). One check on the path covers each module's platform
 * routes, so a new one is covered without asking.
 */
class ArchivedTenantInterceptor implements HandlerInterceptor {

  /** Matches every platform route that acts on one tenant. */
  static final String PATHS = "/api/v1/platform/tenants/{tenantId}/**";

  /** The tenant's own status changes, which check for themselves what may follow what. */
  static final String STATUS_CHANGES =
      "/api/v1/platform/tenants/{tenantId}/{change:suspend|reactivate|archive}";

  private static final PathPattern TENANT_PATH = PathPatternParser.defaultInstance.parse(PATHS);

  private static final Set<HttpMethod> READS =
      Set.of(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.OPTIONS);

  private final Supplier<TenantLifecycle> lifecycle;

  /**
   * Creates the interceptor.
   *
   * @param lifecycle knows which tenants are archived
   */
  ArchivedTenantInterceptor(Supplier<TenantLifecycle> lifecycle) {
    this.lifecycle = lifecycle;
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    if (!READS.contains(HttpMethod.valueOf(request.getMethod()))) {
      // Read with this class's own pattern, so a route that names its variable otherwise counts
      // too.
      PathPattern.PathMatchInfo path =
          TENANT_PATH.matchAndExtract(ServletRequestPathUtils.getParsedRequestPath(request));
      if (path != null) {
        refuseWhenArchived(path.getUriVariables().get("tenantId"));
      }
    }
    return true;
  }

  private void refuseWhenArchived(String tenantId) {
    UUID id;
    try {
      id = UUID.fromString(tenantId);
    } catch (IllegalArgumentException notAnId) {
      return; // the controller answers 400 for it
    }
    lifecycle.get().requireNotArchived(id);
  }
}

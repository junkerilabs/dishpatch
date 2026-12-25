package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.application.TenantLifecycle;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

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
    if (!READS.contains(HttpMethod.valueOf(request.getMethod()))
        && request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE)
            instanceof Map<?, ?> path
        && path.get("tenantId") instanceof String tenantId) {
      refuseWhenArchived(tenantId);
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

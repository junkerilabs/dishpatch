package dev.manish.dishpatch.shared.tenancy;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Whether a tenant exists, for platform routes that act inside a tenant chosen in the path
 * (KAN-157). The platform module implements it, so other modules need not depend on it.
 */
public interface TenantDirectory {

  /**
   * Whether the tenant exists, in any status.
   *
   * @param tenantId the tenant
   * @return {@code true} when it exists
   */
  boolean exists(UUID tenantId);

  /**
   * Whether the tenant's requests are served: it exists and is neither suspended nor archived.
   *
   * @param tenantId the tenant
   * @return {@code true} while they are
   */
  boolean isServed(UUID tenantId);

  /**
   * Runs work inside a tenant chosen in a platform route's path, so tenant-side use cases and the
   * tenant's audit log apply as they do for the tenant's own staff.
   *
   * @param tenantId the tenant
   * @param work what to run with the tenant bound
   * @param <T> what the work returns
   * @return what the work returned
   * @throws DomainException with {@code NOT_FOUND} when there is no such tenant
   */
  @SuppressWarnings("try")
  default <T> T within(UUID tenantId, Supplier<T> work) {
    if (!exists(tenantId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No tenant %s".formatted(tenantId));
    }
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return work.get();
    }
  }
}

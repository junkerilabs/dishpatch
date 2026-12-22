package dev.manish.dishpatch.shared.tenancy;

import java.util.UUID;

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
}

package dev.manish.dishpatch.platform.api;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * A tenant as operators see it (KAN-156).
 *
 * @param id the tenant id
 * @param slug the fixed short name
 * @param name the name people read
 * @param status whether its requests are served
 * @param createdAt when it was opened
 * @param updatedAt when it last changed
 */
record TenantResponse(
    UUID id, String slug, String name, TenantStatus status, Instant createdAt, Instant updatedAt) {

  static TenantResponse of(Tenant tenant) {
    return new TenantResponse(
        tenant.getId(),
        tenant.getSlug(),
        tenant.getName(),
        tenant.getStatus(),
        tenant.getCreatedAt(),
        tenant.getUpdatedAt());
  }
}

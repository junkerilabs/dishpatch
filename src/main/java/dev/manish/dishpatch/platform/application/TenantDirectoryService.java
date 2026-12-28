package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.domain.TenantStatus;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.tenancy.TenantDirectory;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Answers whether a tenant exists, for other modules' platform routes (KAN-157). */
@Service
class TenantDirectoryService implements TenantDirectory {

  private final TenantRepository tenants;

  TenantDirectoryService(TenantRepository tenants) {
    this.tenants = tenants;
  }

  @Override
  @Transactional(readOnly = true)
  public boolean exists(UUID tenantId) {
    return tenants.findById(tenantId).isPresent();
  }

  @Override
  @Transactional(readOnly = true)
  public boolean isServed(UUID tenantId) {
    return tenants
        .findById(tenantId)
        .filter(tenant -> tenant.getStatus() == TenantStatus.ACTIVE)
        .isPresent();
  }
}

package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.RestaurantNames;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantStatus;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.tenancy.TenantDirectory;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Answers whether a tenant exists (KAN-157) and what it is called, for other modules. */
@Service
class TenantDirectoryService implements TenantDirectory, RestaurantNames {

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

  @Override
  @Transactional(readOnly = true)
  public String currentName() {
    return tenants
        .findById(TenantContext.require())
        .map(Tenant::getName)
        .orElseThrow(() -> new IllegalStateException("The bound restaurant is gone"));
  }
}

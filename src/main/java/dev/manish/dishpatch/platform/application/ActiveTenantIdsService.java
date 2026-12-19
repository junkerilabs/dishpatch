package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantStatus;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.jobs.ActiveTenantIds;
import java.util.UUID;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Window;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Lists active tenants for jobs that run for every tenant, 100 at a time. */
@Service
class ActiveTenantIdsService implements ActiveTenantIds {

  private final TenantRepository tenants;

  /**
   * Creates the service.
   *
   * @param tenants reads tenants by status
   */
  ActiveTenantIdsService(TenantRepository tenants) {
    this.tenants = tenants;
  }

  @Override
  @Transactional(readOnly = true)
  public Window<UUID> page(ScrollPosition position) {
    return tenants.findFirst100ByStatusOrderById(TenantStatus.ACTIVE, position).map(Tenant::getId);
  }
}

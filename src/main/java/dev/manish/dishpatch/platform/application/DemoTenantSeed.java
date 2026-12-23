package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.seed.DemoSeed;
import dev.manish.dishpatch.shared.seed.DemoSeedConfiguration;
import dev.manish.dishpatch.shared.seed.DemoSeedStep;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** The demo seed's tenant (KAN-27), opened the way an operator opens one. */
@Component
@Profile(DemoSeedConfiguration.PROFILE)
@Order(100)
public class DemoTenantSeed implements DemoSeedStep {

  /** The demo tenant's slug, which requests name in the {@code X-Tenant} header. */
  public static final String SLUG = "demo";

  private static final String NAME = "Demo Restaurant";

  private static final Logger LOG = LoggerFactory.getLogger(DemoTenantSeed.class);

  private final TenantRepository tenants;
  private final TenantLifecycle lifecycle;

  /**
   * Creates the step.
   *
   * @param tenants finds a tenant made by an earlier run
   * @param lifecycle opens the tenant
   */
  public DemoTenantSeed(TenantRepository tenants, TenantLifecycle lifecycle) {
    this.tenants = tenants;
    this.lifecycle = lifecycle;
  }

  @Override
  public DemoSeed seed(DemoSeed demo) {
    Optional<Tenant> existing = tenants.findBySlug(SLUG);
    if (existing.isPresent()) {
      LOG.info("Demo tenant {} already exists; keeping it", SLUG);
      return demo.withTenantId(existing.get().getId());
    }
    Tenant created = lifecycle.create(SLUG, NAME);
    LOG.info("Created demo tenant {}", SLUG);
    return demo.withTenantId(created.getId());
  }
}

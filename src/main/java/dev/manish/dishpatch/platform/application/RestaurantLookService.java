package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.RestaurantLooks;
import dev.manish.dishpatch.platform.domain.Branding;
import dev.manish.dishpatch.platform.domain.SiteDesign;
import dev.manish.dishpatch.platform.domain.SiteLook;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.SiteDesignRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Tells other modules how the bound restaurant's website looks. */
@Service
class RestaurantLookService implements RestaurantLooks {

  private final TenantRepository tenants;
  private final SiteDesignRepository designs;

  RestaurantLookService(TenantRepository tenants, SiteDesignRepository designs) {
    this.tenants = tenants;
    this.designs = designs;
  }

  @Override
  @Transactional(readOnly = true)
  public RestaurantLook currentLook() {
    Branding branding =
        tenants
            .findById(TenantContext.require())
            .map(Tenant::getBranding)
            .orElseThrow(() -> new IllegalStateException("The bound restaurant is gone"));
    SiteLook look = designs.findCurrent().map(SiteDesign::getLook).orElse(SiteLook.DEFAULT);
    return new RestaurantLook(
        look.theme().name(),
        Optional.ofNullable(branding.logoUrl()),
        Optional.ofNullable(branding.brandColor()));
  }
}

package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.infrastructure.PlanRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.web.PublicClientKeys;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the platform's use cases: the storefront's client configuration, branding and plans. */
@Configuration(proxyBeanMethods = false)
class PlatformConfiguration {

  /**
   * The client configuration and branding use cases.
   *
   * @param tenants the tenant table
   * @param keySources the public keys each module adds
   * @param events publishes audit events
   * @return the use cases
   */
  @Bean
  Storefronts storefronts(
      TenantRepository tenants,
      List<PublicClientKeys> keySources,
      ApplicationEventPublisher events) {
    return new Storefronts(tenants, keySources, events);
  }

  /**
   * The platform's plans, also read by other modules as the {@code PlanCatalog}.
   *
   * @param plans the plan table
   * @param events where audit events are published
   * @return the use cases
   */
  @Bean
  Plans plans(PlanRepository plans, ApplicationEventPublisher events) {
    return new Plans(plans, events);
  }

  /**
   * Operators' tenant lifecycle: open, suspend, reactivate, archive.
   *
   * @param tenants the tenant table
   * @param events where audit events are published
   * @return the use cases
   */
  @Bean
  TenantLifecycle tenantLifecycle(TenantRepository tenants, ApplicationEventPublisher events) {
    return new TenantLifecycle(tenants, events);
  }

  /**
   * Operators' tenant list, name and branding.
   *
   * @param tenants the tenant table
   * @param lifecycle loads tenants
   * @param storefronts the branding use cases
   * @param events where audit events are published
   * @return the use cases
   */
  @Bean
  TenantProfiles tenantProfiles(
      TenantRepository tenants,
      TenantLifecycle lifecycle,
      Storefronts storefronts,
      ApplicationEventPublisher events) {
    return new TenantProfiles(tenants, lifecycle, storefronts, events);
  }
}

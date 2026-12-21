package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.web.PublicClientKeys;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the storefront's client configuration and branding. */
@Configuration(proxyBeanMethods = false)
class StorefrontConfiguration {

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
}

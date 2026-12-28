package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.identity.OperatorAccessSessions;
import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.platform.infrastructure.DesignRequestRepository;
import dev.manish.dishpatch.platform.infrastructure.DnsTxtRecords;
import dev.manish.dishpatch.platform.infrastructure.PlanRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantDomainRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.media.ImageUploads;
import dev.manish.dishpatch.shared.web.PublicClientKeys;
import java.time.Clock;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;

/** Wires the platform's use cases: the storefront's client configuration, branding and plans. */
@Configuration(proxyBeanMethods = false)
class PlatformConfiguration {

  /**
   * The client configuration and branding use cases.
   *
   * @param tenants the tenant table
   * @param keySources the public keys each module adds
   * @param uploads deletes replaced logos
   * @param events publishes audit events
   * @return the use cases
   */
  @Bean
  Storefronts storefronts(
      TenantRepository tenants,
      List<PublicClientKeys> keySources,
      ImageUploads uploads,
      ApplicationEventPublisher events) {
    return new Storefronts(tenants, keySources, uploads, events);
  }

  /**
   * Uploaded logos.
   *
   * @param storefronts the branding use cases
   * @param uploads signs and checks uploads
   * @return the use cases
   */
  @Bean
  LogoUploads logoUploads(Storefronts storefronts, ImageUploads uploads) {
    return new LogoUploads(storefronts, uploads);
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
   * @param operatorAccess operators' sessions inside a tenant
   * @param events where audit events are published
   * @return the use cases
   */
  @Bean
  TenantLifecycle tenantLifecycle(
      TenantRepository tenants,
      OperatorAccessSessions operatorAccess,
      ApplicationEventPublisher events) {
    return new TenantLifecycle(tenants, operatorAccess, events);
  }

  /**
   * Operators' tenant list, name and branding.
   *
   * @param tenants the tenant table
   * @param lifecycle loads tenants
   * @param storefronts the branding use cases
   * @param logos the logo upload use cases
   * @param events where audit events are published
   * @return the use cases
   */
  @Bean
  TenantProfiles tenantProfiles(
      TenantRepository tenants,
      TenantLifecycle lifecycle,
      Storefronts storefronts,
      LogoUploads logos,
      ApplicationEventPublisher events) {
    return new TenantProfiles(tenants, lifecycle, storefronts, logos, events);
  }

  /**
   * Reads TXT records with the system's DNS resolvers.
   *
   * @return the lookup
   */
  @Bean
  DnsTxtRecords dnsTxtRecords() {
    return new DnsTxtRecords(null);
  }

  /**
   * Operators' tenant domains.
   *
   * @param lifecycle loads tenants
   * @param domains the domain table
   * @param dns reads TXT records
   * @param events where audit events are published
   * @param transactions runs the reads and the write around the DNS lookup
   * @return the use cases
   */
  @Bean
  TenantDomains tenantDomains(
      TenantLifecycle lifecycle,
      TenantDomainRepository domains,
      DnsTxtRecords dns,
      ApplicationEventPublisher events,
      TransactionTemplate transactions) {
    return new TenantDomains(lifecycle, domains, dns, events, transactions, Clock.systemUTC());
  }

  /**
   * Design changes owners ask for and operators work through.
   *
   * @param tenants the tenant table
   * @param lifecycle loads tenants for operators
   * @param requests the design request table
   * @param owners names the owner who sends a request
   * @param events where audit events are published
   * @param transactions runs an operator's change once the tenant is bound
   * @param clock when a request is done
   * @return the use cases
   */
  @Bean
  DesignRequests designRequests(
      TenantRepository tenants,
      TenantLifecycle lifecycle,
      DesignRequestRepository requests,
      OwnerContacts owners,
      ApplicationEventPublisher events,
      TransactionTemplate transactions,
      Clock clock) {
    return new DesignRequests(tenants, lifecycle, requests, owners, events, transactions, clock);
  }
}

package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantDomain;
import dev.manish.dishpatch.platform.domain.TenantStatus;
import dev.manish.dishpatch.platform.infrastructure.TenantDomainRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.tenancy.TenancyErrorCode;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Finds the tenant a request names (ADR 0012): the slug in the {@code X-Tenant} header, or else the
 * registered storefront domain the request was sent to. There is no fallback tenant.
 */
@Service
public class TenantResolver {

  private final TenantRepository tenants;
  private final TenantDomainRepository domains;

  /**
   * Creates the resolver.
   *
   * @param tenants looks tenants up by slug
   * @param domains looks storefront domains up by host
   */
  TenantResolver(TenantRepository tenants, TenantDomainRepository domains) {
    this.tenants = tenants;
    this.domains = domains;
  }

  /**
   * Resolves the tenant of a request. The header wins when present, so the host is looked up only
   * for storefront requests that send no header.
   *
   * @param headerSlug the {@code X-Tenant} header, or {@code null} when absent
   * @param host the host name the request was sent to
   * @return the id of the active tenant
   * @throws DomainException {@code TENANT_REQUIRED} when neither names a tenant, {@code
   *     TENANT_NOT_FOUND} for an unknown slug and {@code TENANT_SUSPENDED} for a suspended tenant
   */
  @Transactional(readOnly = true)
  public UUID resolve(String headerSlug, String host) {
    Tenant tenant;
    if (headerSlug != null && !headerSlug.isBlank()) {
      tenant =
          tenants
              .findBySlug(headerSlug.strip())
              .orElseThrow(() ->
                  new DomainException(
                      TenancyErrorCode.TENANT_NOT_FOUND, "No tenant matches the X-Tenant header."));
    } else {
      tenant =
          byDomain(host)
              .orElseThrow(() ->
                  new DomainException(
                      TenancyErrorCode.TENANT_REQUIRED, "Name the tenant in the X-Tenant header."));
    }
    if (tenant.getStatus() == TenantStatus.ARCHIVED) {
      throw new DomainException(
          TenancyErrorCode.TENANT_NOT_FOUND, "No tenant matches the request.");
    }
    if (tenant.getStatus() == TenantStatus.SUSPENDED) {
      throw new DomainException(TenancyErrorCode.TENANT_SUSPENDED, "This tenant is suspended.");
    }
    return tenant.getId();
  }

  /**
   * Finds the tenant whose registered storefront domain is the request's host.
   *
   * @param host the host name the request was sent to, in any letter case
   * @return the tenant, or empty when the host is blank, not registered or not yet verified
   */
  private Optional<Tenant> byDomain(String host) {
    if (host == null || host.isBlank()) {
      return Optional.empty();
    }
    return domains
        .findByDomainAndVerifiedAtIsNotNull(TenantDomain.normalize(host))
        .map(TenantDomain::getTenant);
  }
}

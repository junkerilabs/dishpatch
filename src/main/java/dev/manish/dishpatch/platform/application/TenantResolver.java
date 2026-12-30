package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantDomain;
import dev.manish.dishpatch.platform.domain.TenantStatus;
import dev.manish.dishpatch.platform.infrastructure.TenantDomainRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.tenancy.TenancyErrorCode;
import java.net.URI;
import java.util.Locale;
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
    return requireServed(tenant).getId();
  }

  /**
   * Finds the restaurant a person means, for an app that has to name it in {@code X-Tenant}
   * (KAN-364).
   *
   * @param address its short name, or the address of its website as people type or copy it, such as
   *     {@code shop.example.com} or {@code https://shop.example.com/menu}
   * @return the active tenant
   * @throws DomainException {@code TENANT_NOT_FOUND} when nothing matches and {@code
   *     TENANT_SUSPENDED} for a suspended tenant
   */
  @Transactional(readOnly = true)
  public Tenant find(String address) {
    String typed = address.strip();
    return requireServed(
        tenants
            .findBySlug(typed.toLowerCase(Locale.ROOT))
            .or(() -> TenantDomain.canonical(host(typed)).flatMap(this::byDomain))
            .orElseThrow(() ->
                new DomainException(
                    TenancyErrorCode.TENANT_NOT_FOUND, "No restaurant has this address.")));
  }

  /**
   * Finds the restaurant that made a code, for a device that has to name it in {@code X-Tenant}
   * (KAN-386).
   *
   * @param tenantId the restaurant
   * @return the active tenant
   * @throws DomainException {@code TENANT_NOT_FOUND} when there is none and {@code
   *     TENANT_SUSPENDED} for a suspended tenant
   */
  @Transactional(readOnly = true)
  public Tenant find(UUID tenantId) {
    return requireServed(
        tenants
            .findById(tenantId)
            .orElseThrow(() ->
                new DomainException(
                    TenancyErrorCode.TENANT_NOT_FOUND, "No tenant matches the request.")));
  }

  /** The host in what a person typed or copied, or the text itself when there is none to read. */
  private static String host(String typed) {
    try {
      String host = URI.create(typed.contains("://") ? typed : "https://" + typed).getHost();
      return host == null ? typed : host;
    } catch (IllegalArgumentException e) {
      return typed;
    }
  }

  private static Tenant requireServed(Tenant tenant) {
    if (tenant.getStatus() == TenantStatus.ARCHIVED) {
      throw new DomainException(
          TenancyErrorCode.TENANT_NOT_FOUND, "No tenant matches the request.");
    }
    if (tenant.getStatus() == TenantStatus.SUSPENDED) {
      throw new DomainException(TenancyErrorCode.TENANT_SUSPENDED, "This tenant is suspended.");
    }
    return tenant;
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

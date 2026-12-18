package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.Locale;
import java.util.Objects;

/**
 * A host name a tenant's customer storefront is served on. A request to that host names the tenant
 * without the {@code X-Tenant} header.
 *
 * <p>The row is found by its domain before any tenant is known, so it is not filtered by tenant.
 */
@Entity
@GlobalEntity("read to resolve a request by its host before any tenant is bound")
@Table(name = "tenant_domains")
public class TenantDomain extends AuditedEntity {

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "tenant_id", nullable = false, updatable = false)
  private Tenant tenant;

  @Column(nullable = false, updatable = false)
  private String domain;

  /** For Hibernate, which creates instances when it loads rows. */
  protected TenantDomain() {}

  /**
   * Registers a host name for a tenant.
   *
   * @param tenant the tenant the host serves
   * @param domain the host name, in any case; it is stored in lower case
   */
  public TenantDomain(Tenant tenant, String domain) {
    this.tenant = Objects.requireNonNull(tenant, "tenant");
    this.domain = normalize(domain);
  }

  /**
   * The form host names are stored and looked up in. DNS names are case-insensitive, so {@code
   * Pasta.Example.com} and {@code pasta.example.com} are the same host.
   *
   * @param domain a host name as written by a person or sent in a {@code Host} header
   * @return the host name without surrounding spaces, in lower case
   */
  public static String normalize(String domain) {
    return Objects.requireNonNull(domain, "domain").strip().toLowerCase(Locale.ROOT);
  }

  /**
   * The tenant this host serves.
   *
   * @return the tenant, loaded when first read unless the query fetched it
   */
  public Tenant getTenant() {
    return tenant;
  }

  /**
   * The host name.
   *
   * @return the host name in lower case
   */
  public String getDomain() {
    return domain;
  }
}

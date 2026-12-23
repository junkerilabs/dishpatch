package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.TenantDomain;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.repository.Repository;

/** Reads and saves the host names tenants' storefronts are served on. */
public interface TenantDomainRepository extends Repository<TenantDomain, UUID> {

  /**
   * Registers a host name.
   *
   * @param tenantDomain the host name and its tenant
   * @return the saved row
   */
  TenantDomain save(TenantDomain tenantDomain);

  /**
   * Saves a host name and writes it at once, so a taken name fails here.
   *
   * @param tenantDomain the host name and its tenant
   * @return the saved row
   */
  TenantDomain saveAndFlush(TenantDomain tenantDomain);

  /**
   * Finds the tenant a verified host serves, fetching the tenant in the same query. Unverified
   * hosts route nothing.
   *
   * @param domain the host name, already passed through {@link TenantDomain#normalize}
   * @return the host's row with its tenant, or empty when the host is not registered or verified
   */
  @EntityGraph(attributePaths = "tenant")
  Optional<TenantDomain> findByDomainAndVerifiedAtIsNotNull(String domain);

  /**
   * A tenant's host names.
   *
   * @param tenantId the tenant
   * @return its host names, in alphabetical order
   */
  @BoundedResult("a tenant has at most TenantDomain.MAX_PER_TENANT domains")
  List<TenantDomain> findByTenantIdOrderByDomain(UUID tenantId);

  /**
   * The tenant's host name that was verified first, by name when two were verified at once.
   *
   * @param tenantId the tenant
   * @return the host name, or empty while none is verified
   */
  Optional<TenantDomain> findFirstByTenantIdAndVerifiedAtIsNotNullOrderByVerifiedAtAscDomainAsc(
      UUID tenantId);

  /**
   * How many host names a tenant has.
   *
   * @param tenantId the tenant
   * @return the count
   */
  long countByTenantId(UUID tenantId);

  /**
   * One of a tenant's host names.
   *
   * @param id the host name's id
   * @param tenantId the tenant
   * @return the row, or empty when the tenant has no such host name
   */
  Optional<TenantDomain> findByIdAndTenantId(UUID id, UUID tenantId);

  /**
   * Removes a host name.
   *
   * @param tenantDomain the row
   */
  void delete(TenantDomain tenantDomain);
}

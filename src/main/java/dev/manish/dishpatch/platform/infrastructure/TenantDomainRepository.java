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
   * Finds the tenant a host serves, fetching the tenant in the same query.
   *
   * @param domain the host name, already passed through {@link TenantDomain#normalize}
   * @return the host's row with its tenant, or empty when the host is not registered
   */
  @EntityGraph(attributePaths = "tenant")
  Optional<TenantDomain> findByDomain(String domain);

  /**
   * A tenant's host names.
   *
   * @param tenantId the tenant
   * @return its rows, by host name
   */
  @BoundedResult("a restaurant serves its storefront on a handful of host names")
  List<TenantDomain> findByTenantIdOrderByDomain(UUID tenantId);
}

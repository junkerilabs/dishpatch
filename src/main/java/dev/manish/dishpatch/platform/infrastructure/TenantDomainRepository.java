package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.TenantDomain;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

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
   * Verified host names of every tenant, a batch at a time.
   *
   * @param after the id the last batch ended with, or the lowest id to start
   * @param limit the size of a batch
   * @return the next host names, by id
   */
  @EntityGraph(attributePaths = "tenant")
  List<TenantDomain> findByVerifiedAtIsNotNullAndIdGreaterThanOrderById(UUID after, Limit limit);

  /**
   * The tenant's host name that was verified first, by name when two were verified at once. One
   * whose verification record went missing is left out, since it may be someone else's by now.
   *
   * @param tenantId the tenant
   * @return the host name, or empty while none is verified
   */
  @Query(
      """
      select d from TenantDomain d
      where d.tenant.id = :tenantId and d.verifiedAt is not null and d.recordMissingSince is null
      order by d.verifiedAt, d.domain
      limit 1
      """)
  Optional<TenantDomain> findPrimary(@Param("tenantId") UUID tenantId);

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

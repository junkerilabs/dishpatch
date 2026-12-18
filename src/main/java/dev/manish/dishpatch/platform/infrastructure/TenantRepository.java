package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.Tenant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves tenants. */
public interface TenantRepository extends Repository<Tenant, UUID> {

  /**
   * Inserts a new tenant or updates a loaded one.
   *
   * @param tenant the tenant to save
   * @return the saved tenant
   */
  Tenant save(Tenant tenant);

  /**
   * Finds a tenant by its id, as operator endpoints name it.
   *
   * @param id the tenant's id
   * @return the tenant, or empty when there is none
   */
  Optional<Tenant> findById(UUID id);

  /**
   * Finds a tenant by the slug a request names in its {@code X-Tenant} header.
   *
   * @param slug the slug, exactly as stored
   * @return the tenant, or empty when there is none
   */
  Optional<Tenant> findBySlug(String slug);
}

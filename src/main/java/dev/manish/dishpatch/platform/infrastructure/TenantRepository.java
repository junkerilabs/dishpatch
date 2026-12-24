package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantStatus;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Window;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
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
   * Saves a loaded tenant and writes it now, so its new version is known.
   *
   * @param tenant the tenant to save
   * @return the saved tenant
   */
  Tenant saveAndFlush(Tenant tenant);

  /**
   * Finds a tenant by its id, as operator endpoints name it.
   *
   * @param id the tenant's id
   * @return the tenant, or empty when there is none
   */
  Optional<Tenant> findById(UUID id);

  /**
   * Finds a tenant and locks its row until the transaction ends, so changes that count something of
   * the tenant's first run one at a time.
   *
   * @param id the tenant's id
   * @return the tenant, or empty when there is none
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<Tenant> findLockedById(UUID id);

  /**
   * Finds a tenant by the slug a request names in its {@code X-Tenant} header.
   *
   * @param slug the slug, exactly as stored
   * @return the tenant, or empty when there is none
   */
  Optional<Tenant> findBySlug(String slug);

  /**
   * One page of up to 100 tenants with a status, in id order, for keyset scrolling.
   *
   * @param status the status to match
   * @param position where the previous page ended, or {@code ScrollPosition.keyset()} for the start
   * @return the page and the position to continue from
   */
  Window<Tenant> findFirst100ByStatusOrderById(TenantStatus status, ScrollPosition position);

  /**
   * Pages tenants for operators, optionally in one status or matching text in the name or slug.
   *
   * @param status only this status, or {@code null} for all
   * @param pattern a {@code LIKE} pattern in lower case, or {@code null} for all
   * @param pageable the page, with its order
   * @return one page of tenants
   */
  @Query(
      """
      select t from Tenant t
      where (:status is null or t.status = :status)
        and (:pattern is null
          or lower(t.name) like :pattern escape '\\'
          or t.slug like :pattern escape '\\')
      """)
  Page<Tenant> search(TenantStatus status, String pattern, Pageable pageable);
}

package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.DesignRequest;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.Repository;

/** Reads and saves the design changes restaurants ask for (KAN-312). */
public interface DesignRequestRepository extends Repository<DesignRequest, UUID> {

  /**
   * Saves a request and writes it at once, so its time is known.
   *
   * @param request the request
   * @return the saved row
   */
  DesignRequest saveAndFlush(DesignRequest request);

  /**
   * Finds a request with its tenant.
   *
   * @param id the request
   * @return the row, or empty when there is none
   */
  @EntityGraph(attributePaths = "tenant")
  Optional<DesignRequest> findWithTenantById(UUID id);

  /**
   * Finds one of a tenant's requests and locks the row until the transaction ends, so two operators
   * cannot both mark it done.
   *
   * @param id the request
   * @param tenantId the tenant
   * @return the row, or empty when the tenant has no such request
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<DesignRequest> findLockedByIdAndTenantId(UUID id, UUID tenantId);

  /**
   * Pages one tenant's requests.
   *
   * @param tenantId the tenant
   * @param pageable the page and order
   * @return one page
   */
  @EntityGraph(attributePaths = "tenant")
  Page<DesignRequest> findByTenantId(UUID tenantId, Pageable pageable);

  /**
   * Pages every tenant's open requests.
   *
   * @param pageable the page and order
   * @return one page
   */
  @EntityGraph(attributePaths = "tenant")
  Page<DesignRequest> findByDoneAtIsNull(Pageable pageable);

  /**
   * How many open requests a tenant has.
   *
   * @param tenantId the tenant
   * @return the count
   */
  long countByTenantIdAndDoneAtIsNull(UUID tenantId);
}

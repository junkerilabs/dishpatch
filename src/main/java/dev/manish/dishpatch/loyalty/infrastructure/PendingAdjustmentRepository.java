package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.PendingAdjustment;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's manager adjustments that wait for an owner (KAN-261). */
public interface PendingAdjustmentRepository extends Repository<PendingAdjustment, UUID> {

  /**
   * Saves a new or decided request.
   *
   * @param adjustment the request
   * @return the saved request
   */
  PendingAdjustment saveAndFlush(PendingAdjustment adjustment);

  /**
   * Finds a request and locks it until the transaction ends, so two owners can't both decide it.
   *
   * @param id the request
   * @return the request, or empty when the tenant has none with that id
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<PendingAdjustment> findLockedById(UUID id);

  /**
   * Requests in one state, oldest first.
   *
   * @param status the state
   * @param limit the most to return
   * @return the requests
   */
  List<PendingAdjustment> findByStatusOrderByCreatedAtAscIdAsc(
      PendingAdjustment.Status status, Limit limit);
}

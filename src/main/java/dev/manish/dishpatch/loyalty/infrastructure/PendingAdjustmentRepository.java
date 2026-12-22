package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.PendingAdjustment;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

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

  /**
   * Requests still waiting that were made before a time, oldest first, locked until the transaction
   * ends so an owner can't decide one while it expires.
   *
   * @param status {@link PendingAdjustment.Status#PENDING}
   * @param before the latest creation time
   * @param limit the most to return
   * @return the requests
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  List<PendingAdjustment> findByStatusAndCreatedAtBeforeOrderByCreatedAtAscIdAsc(
      PendingAdjustment.Status status, Instant before, Limit limit);

  /**
   * The points a manager's requests add since a time while they wait or once approved, which count
   * toward the manager's daily total (KAN-261).
   *
   * @param staffId the manager
   * @param since the start of the window
   * @return the sum of their requests that add points; zero when there are none
   */
  default long reservedSince(UUID staffId, Instant since) {
    return sumAddedSince(
        staffId,
        List.of(PendingAdjustment.Status.PENDING, PendingAdjustment.Status.APPROVED),
        since);
  }

  /**
   * The points a manager's requests in some states add since a time; see {@link #reservedSince}.
   *
   * @param staffId the manager
   * @param statuses the states that count
   * @param since the start of the window
   * @return the sum of their requests that add points
   */
  @Query(
      """
      select coalesce(sum(p.points), 0) from PendingAdjustment p
       where p.requestedBy = :staffId and p.status in :statuses and p.points > 0
         and p.createdAt >= :since
      """)
  long sumAddedSince(
      @Param("staffId") UUID staffId,
      @Param("statuses") Collection<PendingAdjustment.Status> statuses,
      @Param("since") Instant since);
}

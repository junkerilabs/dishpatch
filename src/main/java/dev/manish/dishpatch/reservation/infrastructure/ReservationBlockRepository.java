package dev.manish.dishpatch.reservation.infrastructure;

import dev.manish.dishpatch.reservation.domain.ReservationBlock;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

/** The times locations take no reservations for, in the bound tenant. */
public interface ReservationBlockRepository extends Repository<ReservationBlock, UUID> {

  /**
   * Saves a new block.
   *
   * @param block the block
   * @return the saved row
   */
  ReservationBlock save(ReservationBlock block);

  /**
   * Pages a location's blocks that are not over yet.
   *
   * @param locationId the location
   * @param now blocks that ended by then are left out
   * @param pageable the page and sort
   * @return one page of blocks
   */
  Page<ReservationBlock> findByLocationIdAndEndsAtAfter(
      UUID locationId, Instant now, Pageable pageable);

  /**
   * A location's blocks that cover any part of a stretch of time.
   *
   * @param locationId the location
   * @param to the end of the stretch
   * @param from its start
   * @return the blocks
   */
  @BoundedResult("the blocks staff added by hand that touch one service day")
  List<ReservationBlock> findByLocationIdAndStartsAtBeforeAndEndsAtAfter(
      UUID locationId, Instant to, Instant from);

  /**
   * Finds one of a location's blocks.
   *
   * @param id the block
   * @param locationId the location
   * @return the block, or empty when the location has no such block
   */
  Optional<ReservationBlock> findByIdAndLocationId(UUID id, UUID locationId);

  /**
   * Removes a block, so its time can be booked again.
   *
   * @param block the block
   */
  void delete(ReservationBlock block);
}

package dev.manish.dishpatch.timeclock.infrastructure;

import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.timeclock.domain.TimeEntryChange;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** The corrections of shifts, in the bound tenant. */
public interface TimeEntryChangeRepository extends Repository<TimeEntryChange, UUID> {

  /**
   * Saves a correction.
   *
   * @param change the correction
   * @return the saved row
   */
  TimeEntryChange saveAndFlush(TimeEntryChange change);

  /**
   * The corrections of some shifts.
   *
   * @param timeEntryIds the shifts
   * @return the corrections, earliest first
   */
  @BoundedResult("a few for each shift asked for")
  List<TimeEntryChange> findByTimeEntryIdInOrderByChangedAt(Collection<UUID> timeEntryIds);

  /**
   * The shifts of a location that somebody added or corrected.
   *
   * @param locationId the location
   * @param from the earliest beginning of a shift
   * @param to the end, which is not included
   * @return the shifts
   */
  @BoundedResult("the shifts of one location's team within a year")
  @Query(
      """
      select distinct c.timeEntryId from TimeEntryChange c, TimeEntry e
      where e.id = c.timeEntryId
        and e.locationId = :locationId and e.startedAt >= :from and e.startedAt < :to
      """)
  Set<UUID> findCorrectedAt(
      @Param("locationId") UUID locationId, @Param("from") Instant from, @Param("to") Instant to);

  /**
   * Whether a manager corrected a shift.
   *
   * @param timeEntryId the shift
   * @return true when its times are a manager's
   */
  boolean existsByTimeEntryId(UUID timeEntryId);
}

package dev.manish.dishpatch.timeclock.infrastructure;

import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.timeclock.domain.TimePunch;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** What people pressed at the time clock, in the bound tenant. */
public interface TimePunchRepository extends Repository<TimePunch, UUID> {

  /**
   * Saves what somebody pressed and writes it at once, so the same one sent twice fails here.
   *
   * @param punch what was pressed
   * @return the saved row
   */
  TimePunch saveAndFlush(TimePunch punch);

  /**
   * Whether a till sent this one before.
   *
   * @param tillPunchId the till's id for it
   * @return true when it is on record
   */
  boolean existsByTillPunchId(UUID tillPunchId);

  /**
   * What was pressed in some shifts.
   *
   * @param timeEntryIds the shifts
   * @return all of it, in the order it was pressed
   */
  @BoundedResult("a few for each shift asked for")
  List<TimePunch> findByTimeEntryIdInOrderByPunchedAt(Collection<UUID> timeEntryIds);

  /**
   * The shifts of a location of which a till sent something later.
   *
   * @param locationId the location
   * @param from the earliest beginning of a shift
   * @param to the end, which is not included
   * @return the shifts
   */
  @BoundedResult("the shifts of one location's team within a year")
  @Query(
      """
      select distinct p.timeEntryId from TimePunch p, TimeEntry e
      where e.id = p.timeEntryId and p.offline = true
        and e.locationId = :locationId and e.startedAt >= :from and e.startedAt < :to
      """)
  Set<UUID> findOfflineAt(
      @Param("locationId") UUID locationId, @Param("from") Instant from, @Param("to") Instant to);
}

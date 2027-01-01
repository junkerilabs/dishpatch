package dev.manish.dishpatch.timeclock.infrastructure;

import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.timeclock.domain.TimePunch;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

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
}

package dev.manish.dishpatch.timeclock.infrastructure;

import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.timeclock.domain.TimeEntryChange;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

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
   * Whether a manager corrected a shift.
   *
   * @param timeEntryId the shift
   * @return true when its times are a manager's
   */
  boolean existsByTimeEntryId(UUID timeEntryId);
}

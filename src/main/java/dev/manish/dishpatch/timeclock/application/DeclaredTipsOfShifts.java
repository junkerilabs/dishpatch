package dev.manish.dishpatch.timeclock.application;

import dev.manish.dishpatch.timeclock.DeclaredTips;
import dev.manish.dishpatch.timeclock.domain.TimeEntry;
import dev.manish.dishpatch.timeclock.infrastructure.TimeEntryRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Adds up the cash tips of shifts, which count on the day they began, as their hours do. */
@Service
class DeclaredTipsOfShifts implements DeclaredTips {

  private final TimeEntryRepository entries;

  /**
   * Creates the service.
   *
   * @param entries the shifts
   */
  DeclaredTipsOfShifts(TimeEntryRepository entries) {
    this.entries = entries;
  }

  @Override
  @Transactional(readOnly = true)
  public Map<UUID, BigDecimal> of(UUID locationId, Instant from, Instant to) {
    return entries
        .findByLocationIdAndStartedAtGreaterThanEqualAndStartedAtLessThanOrderByStartedAt(
            locationId, from, to)
        .stream()
        .filter(entry -> !entry.isRemoved() && entry.getTimes().cashTips() != null)
        .collect(
            Collectors.toMap(
                TimeEntry::getUserId, entry -> entry.getTimes().cashTips(), BigDecimal::add));
  }
}

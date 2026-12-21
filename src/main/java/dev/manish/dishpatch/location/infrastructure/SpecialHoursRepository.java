package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.domain.SpecialHours;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's special hours. */
public interface SpecialHoursRepository extends Repository<SpecialHours, UUID> {

  /**
   * Saves special hours for a date.
   *
   * @param specialHours the hours
   * @return the saved row
   */
  SpecialHours save(SpecialHours specialHours);

  /**
   * Reads a location's special hours in a date range, in date order.
   *
   * @param locationId the location
   * @param from the first date, inclusive
   * @param to the last date, inclusive
   * @return the rows in the range
   */
  @BoundedResult("one row per date at most, and callers ask for a range of weeks, not years")
  List<SpecialHours> findByLocationIdAndDateBetweenOrderByDate(
      UUID locationId, LocalDate from, LocalDate to);

  /**
   * Reads the special hours of several locations in a date range, in date order, for a page of
   * locations.
   *
   * @param locationIds the locations
   * @param from the first date, inclusive
   * @param to the last date, inclusive
   * @return the rows in the range
   */
  @BoundedResult("at most one page of locations, one row per date, over a range of weeks")
  List<SpecialHours> findByLocationIdInAndDateBetweenOrderByDate(
      Collection<UUID> locationIds, LocalDate from, LocalDate to);

  /** Writes pending removals now, before a new row for the same date is inserted. */
  void flush();

  /**
   * Removes special hours, so the weekly hours apply on that date again.
   *
   * @param specialHours the row
   */
  void delete(SpecialHours specialHours);
}

package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.domain.GeocodeBudgetCallerDay;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** One caller's daily geocoding counts at the current tenant (KAN-266). */
public interface GeocodeBudgetCallerDayRepository extends Repository<GeocodeBudgetCallerDay, UUID> {

  /**
   * Saves the first lookup of a day and writes it at once, so a duplicate day and caller fails
   * here.
   *
   * @param day the row
   * @return the saved row
   */
  GeocodeBudgetCallerDay saveAndFlush(GeocodeBudgetCallerDay day);

  /**
   * The caller's row for a day.
   *
   * @param budgetDay the day, in UTC
   * @param callerHash the SHA-256 hash of who asked
   * @return the row, or empty before the caller's first lookup that day
   */
  Optional<GeocodeBudgetCallerDay> findByBudgetDayAndCallerHash(
      LocalDate budgetDay, String callerHash);

  /**
   * Spends one lookup of a day, only while the caller's count is under the budget. One conditional
   * statement, so concurrent checks cannot both spend the last lookup.
   *
   * @param budgetDay the day, in UTC
   * @param callerHash the SHA-256 hash of who asked
   * @param budget the most lookups the day allows this caller
   * @return 1 when a lookup was spent, 0 when there is no row yet or the budget is spent
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update GeocodeBudgetCallerDay b set b.calls = b.calls + 1"
          + " where b.budgetDay = :budgetDay and b.callerHash = :callerHash"
          + " and b.calls < :budget")
  int spend(
      @Param("budgetDay") LocalDate budgetDay,
      @Param("callerHash") String callerHash,
      @Param("budget") int budget);
}

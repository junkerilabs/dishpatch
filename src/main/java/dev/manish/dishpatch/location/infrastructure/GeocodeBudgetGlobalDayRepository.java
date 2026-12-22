package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.domain.GeocodeBudgetGlobalDay;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** The platform-wide daily geocoding counts (KAN-266). */
public interface GeocodeBudgetGlobalDayRepository extends Repository<GeocodeBudgetGlobalDay, UUID> {

  /**
   * Saves the first lookup of a day and writes it at once, so a duplicate day fails here.
   *
   * @param day the row
   * @return the saved row
   */
  GeocodeBudgetGlobalDay saveAndFlush(GeocodeBudgetGlobalDay day);

  /**
   * The row for a day.
   *
   * @param budgetDay the day, in UTC
   * @return the row, or empty before the day's first lookup
   */
  Optional<GeocodeBudgetGlobalDay> findByBudgetDay(LocalDate budgetDay);

  /**
   * Spends one lookup of a day, only while the count is under the budget. One conditional
   * statement, so concurrent checks cannot both spend the last lookup.
   *
   * @param budgetDay the day, in UTC
   * @param budget the most lookups the day allows
   * @return 1 when a lookup was spent, 0 when there is no row yet or the budget is spent
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      "update GeocodeBudgetGlobalDay b set b.calls = b.calls + 1"
          + " where b.budgetDay = :budgetDay and b.calls < :budget")
  int spend(@Param("budgetDay") LocalDate budgetDay, @Param("budget") int budget);
}

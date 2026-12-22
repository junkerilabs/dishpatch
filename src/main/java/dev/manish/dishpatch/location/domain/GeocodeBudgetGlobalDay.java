package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.LocalDate;
import java.util.Objects;

/**
 * How many Google geocoding lookups every restaurant together has spent on one day (KAN-266), so
 * one tenant's traffic cannot spend the whole platform's Google quota. One row per day; the count
 * only moves through the conditional update in the repository.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@GlobalEntity("the platform-wide geocoding budget belongs to no tenant")
@Table(name = "geocode_budget_global_days")
public class GeocodeBudgetGlobalDay extends AuditedEntity {

  @Column(nullable = false, updatable = false)
  private LocalDate budgetDay;

  @Column(nullable = false)
  private int calls;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected GeocodeBudgetGlobalDay() {}

  /**
   * The first lookup of a day.
   *
   * @param budgetDay the day, in UTC
   */
  public GeocodeBudgetGlobalDay(LocalDate budgetDay) {
    this.budgetDay = Objects.requireNonNull(budgetDay, "budgetDay");
    this.calls = 1;
  }

  /**
   * The day this row counts.
   *
   * @return the day, in UTC
   */
  public LocalDate getBudgetDay() {
    return budgetDay;
  }

  /**
   * Lookups spent that day.
   *
   * @return the count
   */
  public int getCalls() {
    return calls;
  }
}

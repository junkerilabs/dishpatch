package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.LocalDate;
import java.util.Objects;

/**
 * How many Google geocoding lookups one restaurant has spent on one day (KAN-266). One row per
 * tenant and day; the count only moves through the conditional update in the repository, so the
 * daily budget holds under concurrent checks.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "geocode_budget_days")
public class GeocodeBudgetDay extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private LocalDate budgetDay;

  @Column(nullable = false)
  private int calls;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected GeocodeBudgetDay() {}

  /**
   * The first lookup of a day.
   *
   * @param budgetDay the day, in UTC
   */
  public GeocodeBudgetDay(LocalDate budgetDay) {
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

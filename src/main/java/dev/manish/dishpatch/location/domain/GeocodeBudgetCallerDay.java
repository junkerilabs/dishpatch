package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.LocalDate;
import java.util.Objects;

/**
 * How many Google geocoding lookups one caller has spent at one restaurant on one day (KAN-266), so
 * one visitor asking for random addresses cannot spend the restaurant's whole daily budget and
 * block other customers' delivery checks and checkouts. One row per tenant, day and caller; the
 * caller is kept only as a SHA-256 hash of the signed-in user or client address, never the address
 * itself. The count only moves through the conditional update in the repository, so the daily
 * budget holds under concurrent checks.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "geocode_budget_caller_days")
public class GeocodeBudgetCallerDay extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private LocalDate budgetDay;

  @Column(nullable = false, updatable = false, length = 64)
  private String callerHash;

  @Column(nullable = false)
  private int calls;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected GeocodeBudgetCallerDay() {}

  /**
   * The first lookup of a day by this caller.
   *
   * @param budgetDay the day, in UTC
   * @param callerHash the SHA-256 hash of who asked, as 64 lower-case hex digits
   */
  public GeocodeBudgetCallerDay(LocalDate budgetDay, String callerHash) {
    this.budgetDay = Objects.requireNonNull(budgetDay, "budgetDay");
    this.callerHash = Objects.requireNonNull(callerHash, "callerHash");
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
   * Who spent the lookups, hashed.
   *
   * @return the caller hash
   */
  public String getCallerHash() {
    return callerHash;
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

package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.GeocodeBudgetDay;
import dev.manish.dishpatch.location.domain.GeocodeBudgetGlobalDay;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.infrastructure.GeocodeBudgetDayRepository;
import dev.manish.dishpatch.location.infrastructure.GeocodeBudgetGlobalDayRepository;
import dev.manish.dishpatch.location.infrastructure.MapsProperties;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.LocalDate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The daily Google geocoding budgets (KAN-266): one per restaurant and one for the platform, so the
 * public delivery check cannot burn the shared Google quota. A lookup is reserved before the Google
 * call, in one transaction for both budgets; refusing either rolls both back, so a refused check
 * spends nothing. Stored answers never reach here and stay free.
 */
@Component
public class GeocodeBudget {

  private final GeocodeBudgetDayRepository tenantDays;
  private final GeocodeBudgetGlobalDayRepository globalDays;
  private final MapsProperties properties;

  /**
   * Creates the budget.
   *
   * @param tenantDays the current tenant's daily counts
   * @param globalDays the platform's daily counts
   * @param properties the daily budgets
   */
  public GeocodeBudget(
      GeocodeBudgetDayRepository tenantDays,
      GeocodeBudgetGlobalDayRepository globalDays,
      MapsProperties properties) {
    this.tenantDays = tenantDays;
    this.globalDays = globalDays;
    this.properties = properties;
  }

  /**
   * Spends one lookup from both budgets for a day.
   *
   * @param day the day, in UTC
   * @throws DomainException with {@code MAPS_BUDGET_EXHAUSTED} when either budget is spent; the
   *     transaction rolls back, so the other budget is not spent either
   */
  @Transactional
  public void reserve(LocalDate day) {
    if (tenantDays.spend(day, properties.dailyTenantBudget()) == 0) {
      if (tenantDays.findByBudgetDay(day).isPresent()) {
        throw exhausted();
      }
      tenantDays.saveAndFlush(new GeocodeBudgetDay(day));
    }
    if (globalDays.spend(day, properties.dailyGlobalBudget()) == 0) {
      if (globalDays.findByBudgetDay(day).isPresent()) {
        throw exhausted();
      }
      globalDays.saveAndFlush(new GeocodeBudgetGlobalDay(day));
    }
  }

  private static DomainException exhausted() {
    return new DomainException(
        LocationErrorCode.MAPS_BUDGET_EXHAUSTED,
        "Today's address-lookup budget is spent; send a point instead or try tomorrow");
  }
}

package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.GeocodeBudgetCallerDay;
import dev.manish.dishpatch.location.domain.GeocodeBudgetDay;
import dev.manish.dishpatch.location.domain.GeocodeBudgetGlobalDay;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.infrastructure.GeocodeBudgetCallerDayRepository;
import dev.manish.dishpatch.location.infrastructure.GeocodeBudgetDayRepository;
import dev.manish.dishpatch.location.infrastructure.GeocodeBudgetGlobalDayRepository;
import dev.manish.dishpatch.location.infrastructure.MapsProperties;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.LocalDate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The daily Google geocoding budgets (KAN-266): one per caller at a restaurant, one per restaurant
 * and one for the platform, so the public delivery check cannot burn the shared Google quota and
 * one visitor asking for random addresses cannot spend a restaurant's whole day and block other
 * customers' checks and checkouts. A lookup is reserved before the Google call, in one transaction
 * for every budget; refusing any rolls all back, so a refused check spends nothing. Stored answers
 * never reach here and stay free.
 */
@Component
public class GeocodeBudget {

  private final GeocodeBudgetCallerDayRepository callerDays;
  private final GeocodeBudgetDayRepository tenantDays;
  private final GeocodeBudgetGlobalDayRepository globalDays;
  private final MapsProperties properties;

  /**
   * Creates the budget.
   *
   * @param callerDays one caller's daily counts at the current tenant
   * @param tenantDays the current tenant's daily counts
   * @param globalDays the platform's daily counts
   * @param properties the daily budgets
   */
  public GeocodeBudget(
      GeocodeBudgetCallerDayRepository callerDays,
      GeocodeBudgetDayRepository tenantDays,
      GeocodeBudgetGlobalDayRepository globalDays,
      MapsProperties properties) {
    this.callerDays = callerDays;
    this.tenantDays = tenantDays;
    this.globalDays = globalDays;
    this.properties = properties;
  }

  /**
   * Spends one lookup from every budget for a day, the caller's first.
   *
   * @param day the day, in UTC
   * @param callerHash the SHA-256 hash of who asked: the signed-in user, or the client address for
   *     a visitor
   * @throws DomainException with {@code MAPS_BUDGET_EXHAUSTED} when any budget is spent; the
   *     transaction rolls back, so no budget is spent either
   */
  @Transactional
  public void reserve(LocalDate day, String callerHash) {
    if (callerDays.spend(day, callerHash, properties.dailyCallerBudget()) == 0) {
      if (callerDays.findByBudgetDayAndCallerHash(day, callerHash).isPresent()) {
        throw exhausted();
      }
      callerDays.saveAndFlush(new GeocodeBudgetCallerDay(day, callerHash));
    }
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

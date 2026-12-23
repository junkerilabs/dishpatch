package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.infrastructure.GeocodeBudgetCallerDayRepository;
import dev.manish.dishpatch.location.infrastructure.GeocodeBudgetDayRepository;
import dev.manish.dishpatch.location.infrastructure.GeocodeBudgetGlobalDayRepository;
import dev.manish.dishpatch.location.infrastructure.MapsProperties;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The daily geocoding budgets against the real schema (KAN-266): a caller's budget, a tenant's
 * budget and the platform budget all hold, a refused reservation spends none of them, and callers
 * and tenants count apart, so one visitor's random addresses cannot block everyone else.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class GeocodeBudgetIT {

  private static final LocalDate DAY = LocalDate.of(2027, 1, 15);

  @Autowired private GeocodeBudgetCallerDayRepository callerDays;
  @Autowired private GeocodeBudgetDayRepository tenantDays;
  @Autowired private GeocodeBudgetGlobalDayRepository globalDays;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transactions;

  private TwoTenants tenants;

  @BeforeEach
  void setUp() {
    tenants =
        TwoTenants.create(
            tenantRepository, "geo-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
  }

  @Test
  void reserve_tenantBudgetSpent_refusesAndSpendsNoGlobalBudget() {
    GeocodeBudget budget = budget(100, 2, 100);

    reserve(tenants.owner(), budget);
    reserve(tenants.owner(), budget);
    assertThatThrownBy(() -> reserve(tenants.owner(), budget))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(LocationErrorCode.MAPS_BUDGET_EXHAUSTED));

    // The other tenant still has its own budget, and the global count is only the two spent.
    reserve(tenants.other(), budget);
    assertThat(globalCalls()).isEqualTo(3);
  }

  @Test
  void reserve_callerBudgetSpent_refusesThatCallerOnly_andSpendsNoTenantBudget() {
    GeocodeBudget budget = budget(2, 100, 100);
    LocalDate day = DAY.plusDays(2);
    String caller = "a".repeat(64);
    final String otherCaller = "b".repeat(64);

    reserve(tenants.owner(), budget, day, caller);
    reserve(tenants.owner(), budget, day, caller);
    assertThatThrownBy(() -> reserve(tenants.owner(), budget, day, caller))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(LocationErrorCode.MAPS_BUDGET_EXHAUSTED));

    // Another caller at the same restaurant still checks out, and the refused reservation
    // spent neither the tenant nor the global budget: only the three accepted lookups count.
    reserve(tenants.owner(), budget, day, otherCaller);
    assertThat(globalCalls(day)).isEqualTo(3);
  }

  @Test
  void reserve_globalBudgetSpent_refusesEveryTenant() {
    GeocodeBudget budget = budget(100, 100, 1);
    LocalDate day = DAY.plusDays(1);

    reserve(tenants.owner(), budget, day);
    assertThatThrownBy(() -> reserve(tenants.other(), budget, day))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(LocationErrorCode.MAPS_BUDGET_EXHAUSTED));
  }

  private GeocodeBudget budget(int callerBudget, int tenantBudget, int globalBudget) {
    return new GeocodeBudget(
        callerDays,
        tenantDays,
        globalDays,
        new MapsProperties(
            "key", null, Duration.ofDays(30), tenantBudget, globalBudget, callerBudget));
  }

  private void reserve(Tenant tenant, GeocodeBudget budget) {
    reserve(tenant, budget, DAY);
  }

  private void reserve(Tenant tenant, GeocodeBudget budget, LocalDate day) {
    reserve(tenant, budget, day, "c".repeat(64));
  }

  private void reserve(Tenant tenant, GeocodeBudget budget, LocalDate day, String callerHash) {
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              budget.reserve(day, callerHash);
              return null;
            }));
  }

  private int globalCalls() {
    return globalCalls(DAY);
  }

  private int globalCalls(LocalDate day) {
    return transactions.execute(status -> globalDays.findByBudgetDay(day).orElseThrow().getCalls());
  }
}

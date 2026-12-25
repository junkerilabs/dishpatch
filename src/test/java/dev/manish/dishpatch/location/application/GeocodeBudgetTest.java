package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.infrastructure.MapsProperties;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GeocodeBudgetTest {

  @Test
  void spend_pastTheRestaurantsBudget_isRefused_whileAnotherRestaurantGoesOn() {
    GeocodeBudget budget = budget(2, 100);
    UUID first = UUID.randomUUID();

    budget.spend(first);
    budget.spend(first);

    assertExhausted(budget, first);
    assertThatCode(() -> budget.spend(UUID.randomUUID())).doesNotThrowAnyException();
  }

  @Test
  void spend_pastThePlatformsBudget_isRefusedForEveryRestaurant() {
    GeocodeBudget budget = budget(2, 2);
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    budget.spend(first);
    budget.spend(second);

    // The platform is spent, so even a restaurant with its own budget left is refused.
    assertExhausted(budget, first);
    assertExhausted(budget, first);
    assertExhausted(budget, UUID.randomUUID());
  }

  @Test
  void giveBack_returnsTheLookupToTheRestaurantAndThePlatform() {
    GeocodeBudget budget = budget(1, 1);
    UUID tenant = UUID.randomUUID();
    budget.spend(tenant);

    budget.giveBack(tenant);

    assertThatCode(() -> budget.spend(tenant)).doesNotThrowAnyException();
  }

  @Test
  void spendForClient_pastItsBudget_stopsOnlyThatClient_andAnOutageGivesTheLookupBack() {
    GeocodeBudget budget = budget(100, 100);
    String client = TestData.ipv4();
    budget.spendForClient(client);
    budget.spendForClient(client);

    assertThatThrownBy(() -> budget.spendForClient(client))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(LocationErrorCode.MAPS_BUDGET_EXHAUSTED));
    assertThatCode(() -> budget.spendForClient(TestData.ipv6())).doesNotThrowAnyException();

    budget.giveBackToClient(client);

    assertThatCode(() -> budget.spendForClient(client)).doesNotThrowAnyException();
  }

  private static void assertExhausted(GeocodeBudget budget, UUID tenant) {
    assertThatThrownBy(() -> budget.spend(tenant))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(LocationErrorCode.MAPS_BUDGET_EXHAUSTED));
  }

  private static GeocodeBudget budget(int perTenant, int platform) {
    return new GeocodeBudget(
        new MapsProperties("key", null, Duration.ofDays(30), perTenant, platform, 2));
  }
}

package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.infrastructure.MapsProperties;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.ratelimit.DatabaseBuckets;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/** The lookup budgets outlive the instance that counted them (KAN-294). */
@SpringBootTest(properties = "GOOGLE_MAPS_DAILY_CLIENT_BUDGET=3")
@Import(PostgresContainerConfiguration.class)
class GeocodeBudgetIT {

  @Autowired private GeocodeBudget budget;
  @Autowired private MapsProperties properties;
  @Autowired private DataSource dataSource;

  @Test
  void restart_doesNotRefillSpentBudget() {
    String client = TestData.ipv4();
    for (int lookup = 0; lookup < properties.dailyClientBudget(); lookup++) {
      budget.spendForClient(client);
    }

    GeocodeBudget restarted = new GeocodeBudget(properties, new DatabaseBuckets(dataSource));

    assertThatThrownBy(() -> restarted.spendForClient(client))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(LocationErrorCode.MAPS_BUDGET_EXHAUSTED));
  }
}

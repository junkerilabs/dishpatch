package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.order.domain.OrderNumberFormat;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

/** Order numbers against the real database, including many orders placed at once. */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class OrderNumbersIT {

  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
  private static final OrderNumberFormat COUNTING = new OrderNumberFormat("MS-", false);
  private static final OrderNumberFormat DAILY = new OrderNumberFormat("MS-", true);
  // 23:30 and 00:30 in New York on Dec 19 and 20.
  private static final Instant LATE_EVENING = Instant.parse("2026-12-20T04:30:00Z");
  private static final Instant AFTER_MIDNIGHT = Instant.parse("2026-12-20T05:30:00Z");

  @Autowired private OrderNumbers numbers;
  @Autowired private LocationRepository locations;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private SchemaOwner schemaOwner;

  private TwoTenants tenants;
  private UUID locationId;

  @BeforeEach
  void createLocation() {
    tenants =
        TwoTenants.create(tenantRepository, "num-" + UUID.randomUUID().toString().substring(0, 8));
    locationId = inOwner(() -> locations.save(location()).getId());
  }

  @AfterEach
  void removeTenants() {
    List<UUID> ids = List.of(tenants.owner().getId(), tenants.other().getId());
    schemaOwner
        .jdbc()
        .sql("delete from order_number_sequences where tenant_id in (:ids)")
        .param("ids", ids)
        .update();
    schemaOwner
        .jdbc()
        .sql("delete from locations where tenant_id in (:ids)")
        .param("ids", ids)
        .update();
    schemaOwner.jdbc().sql("delete from tenants where id in (:ids)").param("ids", ids).update();
  }

  @Test
  void counting_startsAtOneAndKeepsGoingAcrossDays() {
    assertThat(next(COUNTING, LATE_EVENING)).isEqualTo("MS-1");
    assertThat(next(COUNTING, LATE_EVENING)).isEqualTo("MS-2");
    assertThat(next(COUNTING, AFTER_MIDNIGHT)).isEqualTo("MS-3");
  }

  @Test
  void dailyReset_startsAgainOnTheLocationsNextDate() {
    assertThat(next(DAILY, LATE_EVENING)).isEqualTo("MS-261219-1");
    assertThat(next(DAILY, LATE_EVENING)).isEqualTo("MS-261219-2");
    assertThat(next(DAILY, AFTER_MIDNIGHT)).isEqualTo("MS-261220-1");
  }

  @Test
  void manyOrdersAtOnce_getDifferentNumbers() throws Exception {
    int orders = 40;
    Set<String> given = ConcurrentHashMap.newKeySet();
    List<Callable<Boolean>> work = new ArrayList<>();
    for (int i = 0; i < orders; i++) {
      work.add(() -> given.add(next(COUNTING, LATE_EVENING)));
    }

    ExecutorService pool = Executors.newFixedThreadPool(8);
    try {
      for (Future<Boolean> result : pool.invokeAll(work)) {
        assertThat(result.get()).isTrue();
      }
    } finally {
      pool.shutdown();
    }

    assertThat(given).hasSize(orders).contains("MS-1", "MS-" + orders);
  }

  @Test
  void otherTenantsLocation_isRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(() ->
            TwoTenants.as(
                tenants.other(),
                () ->
                    transaction.execute(
                        status -> numbers.next(locationId, NEW_YORK, COUNTING, LATE_EVENING))));
  }

  @Test
  void withoutTransaction_isRefused() {
    assertThatThrownBy(() ->
            TwoTenants.as(
                tenants.owner(), () -> numbers.next(locationId, NEW_YORK, COUNTING, LATE_EVENING)))
        .isInstanceOf(IllegalTransactionStateException.class);
  }

  private String next(OrderNumberFormat format, Instant now) {
    return inOwner(() -> numbers.next(locationId, NEW_YORK, format, now));
  }

  private static Location location() {
    return new Location(
        "main-street",
        "Main Street",
        new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
        "+12125550123",
        NEW_YORK,
        Currency.getInstance("USD"),
        "MS-");
  }

  private <T> T inOwner(Supplier<T> work) {
    return TwoTenants.as(tenants.owner(), () -> transaction.execute(status -> work.get()));
  }
}

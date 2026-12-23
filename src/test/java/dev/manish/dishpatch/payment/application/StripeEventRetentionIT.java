package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.payment.domain.IntegrationEvent;
import dev.manish.dishpatch.payment.infrastructure.IntegrationEventRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TwoTenants;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs the Stripe event retention update against PostgreSQL (KAN-260): only finished events past
 * the cutoff lose their payload, across every restaurant, and an emptied event is not touched
 * again.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class StripeEventRetentionIT {

  private static final StripeEventRetentionProperties NINETY_DAYS =
      new StripeEventRetentionProperties(Duration.ofDays(90));

  @Autowired private IntegrationEventRepository events;
  @Autowired private LocationRepository locations;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private TenantJdbc tenantJdbc;
  @Autowired private DataSource dataSource;

  @Test
  void expire_emptiesOnlyFinishedEventsPastTheCutoff_forEveryRestaurant_once() {
    Instant now = Instant.now();
    TwoTenants tenants =
        TwoTenants.create(tenantRepository, "retention-%s".formatted(UUID.randomUUID()));
    UUID ownerLocation = saveLocation(tenants.owner());
    UUID otherLocation = saveLocation(tenants.other());
    UUID oldFinished = finished(tenants.owner(), ownerLocation, now.minus(Duration.ofDays(91)));
    UUID otherOldFinished =
        finished(tenants.other(), otherLocation, now.minus(Duration.ofDays(120)));
    UUID recentFinished = finished(tenants.owner(), ownerLocation, now.minus(Duration.ofDays(30)));
    UUID waiting = received(tenants.owner(), ownerLocation).getId();

    int emptied =
        StripeEventRetention.expire(tenantJdbc, NINETY_DAYS, Clock.fixed(now, ZoneOffset.UTC));

    // The database is shared with other tests, so count at least this test's two old events.
    assertThat(emptied).isGreaterThanOrEqualTo(2);
    assertThat(payload(oldFinished)).isEqualTo("{}");
    assertThat(payload(otherOldFinished)).isEqualTo("{}");
    assertThat(payload(recentFinished)).contains("charge.refunded");
    assertThat(payload(waiting)).contains("charge.refunded");
    // A second run leaves this test's rows as they are: emptied ones stay empty, recent ones keep
    // their payload.
    StripeEventRetention.expire(tenantJdbc, NINETY_DAYS, Clock.fixed(now, ZoneOffset.UTC));
    assertThat(payload(oldFinished)).isEqualTo("{}");
    assertThat(payload(recentFinished)).contains("charge.refunded");
  }

  private UUID finished(Tenant tenant, UUID location, Instant at) {
    UUID id = received(tenant, location).getId();
    JdbcClient.create(dataSource)
        .sql("update integration_events set status = 'PROCESSED', processed_at = ? where id = ?")
        .params(Timestamp.from(at), id)
        .update();
    return id;
  }

  private IntegrationEvent received(Tenant tenant, UUID location) {
    String eventId = "evt_%s".formatted(UUID.randomUUID());
    return inTransaction(
        tenant,
        () ->
            events.saveAndFlush(
                IntegrationEvent.received(
                    location,
                    IntegrationProvider.STRIPE,
                    eventId,
                    "charge.refunded",
                    Map.of("id", eventId, "type", "charge.refunded"))));
  }

  private String payload(UUID id) {
    return JdbcClient.create(dataSource)
        .sql("select payload::text from integration_events where id = ?")
        .param(id)
        .query(String.class)
        .single();
  }

  private UUID saveLocation(Tenant tenant) {
    return inTransaction(
        tenant,
        () ->
            locations
                .save(
                    new Location(
                        "main",
                        "Main Street",
                        new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
                        "+12125550123",
                        ZoneId.of("America/New_York"),
                        Currency.getInstance("USD"),
                        "MS-"))
                .getId());
  }

  private <T> T inTransaction(Tenant tenant, Supplier<T> work) {
    return TwoTenants.as(tenant, () -> transaction.execute(status -> work.get()));
  }
}

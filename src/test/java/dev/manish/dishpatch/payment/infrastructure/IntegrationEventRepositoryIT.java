package dev.manish.dishpatch.payment.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.payment.domain.IntegrationEvent;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Maps integration events against the real schema (KAN-144): a redelivered webhook is refused by
 * the database, and one restaurant never sees another's rows.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class IntegrationEventRepositoryIT {

  @Autowired private IntegrationEventRepository events;
  @Autowired private LocationRepository locations;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;

  private TwoTenants tenants;

  @BeforeEach
  void createTenants() {
    tenants = TwoTenants.create(tenantRepository, "integrations-%s".formatted(UUID.randomUUID()));
  }

  @Test
  void otherTenant_seesNoEvent() {
    UUID location = saveLocation(owner());
    IntegrationEvent event = saveReceived(owner(), location, "evt_%s".formatted(UUID.randomUUID()));

    assertThat(inTransaction(other(), () -> events.findById(event.getId()))).isEmpty();
  }

  @Test
  void redeliveredWebhook_isRefused_evenAtAnotherLocation_butAnotherRestaurantKeepsItsOwnCopy() {
    String eventId = "evt_%s".formatted(UUID.randomUUID());
    saveReceived(owner(), saveLocation(owner()), eventId);
    final UUID otherLocation = saveLocation(other());

    assertThatThrownBy(() -> saveReceived(owner(), saveLocation(owner(), "second"), eventId))
        .isInstanceOf(DataIntegrityViolationException.class);
    // One Stripe account sends its events to every endpoint, so another restaurant on the same
    // account receives the same id and must be able to store it.
    saveReceived(other(), otherLocation, eventId);
    assertThat(
            inTransaction(
                owner(),
                () -> events.findByProviderAndExternalEventId(IntegrationProvider.STRIPE, eventId)))
        .isPresent();
  }

  @Test
  void callsMade_needNoProviderId_andManyCanBeStored() {
    UUID location = saveLocation(owner());
    for (int i = 0; i < 2; i++) {
      inTransaction(
          owner(),
          () ->
              events.saveAndFlush(
                  IntegrationEvent.sent(
                      location,
                      IntegrationProvider.STRIPE,
                      "refund.create",
                      Map.of("amount", 500))));
    }

    assertThat(
            JdbcClient.create(dataSource)
                .sql("select count(*) from integration_events where location_id = ?")
                .param(location)
                .query(Long.class)
                .single())
        .isEqualTo(2);
  }

  @Test
  void waitingEvents_areListedOldestFirst_andFinishedOnesAreNot() {
    UUID location = saveLocation(owner());
    IntegrationEvent first = saveReceived(owner(), location, "evt_%s".formatted(UUID.randomUUID()));
    IntegrationEvent second =
        saveReceived(owner(), location, "evt_%s".formatted(UUID.randomUUID()));
    IntegrationEvent done = saveReceived(owner(), location, "evt_%s".formatted(UUID.randomUUID()));
    // Set the receive times apart, so the order does not depend on the clock's resolution.
    JdbcClient jdbc = JdbcClient.create(dataSource);
    String receivedAgo =
        "update integration_events set created_at = now() - ?::interval where id = ?";
    jdbc.sql(receivedAgo).params("3 minutes", first.getId()).update();
    jdbc.sql(receivedAgo).params("2 minutes", second.getId()).update();
    jdbc.sql(receivedAgo).params("1 minute", done.getId()).update();
    inTransaction(
        owner(),
        () -> {
          IntegrationEvent loaded = events.findById(done.getId()).orElseThrow();
          loaded.markProcessed(Instant.now());
          return events.saveAndFlush(loaded);
        });

    List<IntegrationEvent> waiting =
        inTransaction(
            owner(),
            () ->
                events.findByStatusOrderByCreatedAt(
                    IntegrationEvent.Status.RECEIVED, Limit.of(10)));

    assertThat(waiting)
        .extracting(IntegrationEvent::getId)
        .containsExactly(first.getId(), second.getId());
    IntegrationEvent finished =
        inTransaction(owner(), () -> events.findById(done.getId()).orElseThrow());
    assertThat(finished.getProcessedAt()).isPresent();
    assertThat(finished.getPayload()).containsEntry("type", "charge.refunded");
  }

  @Test
  void database_refusesWebhookWithoutProviderId_andUnknownProviders() {
    UUID location = saveLocation(owner());
    JdbcClient jdbc = JdbcClient.create(dataSource);
    String insert =
        """
        insert into integration_events (id, tenant_id, location_id, provider, direction,
            external_event_id, event_type, status, payload)
        values (?, ?, ?, ?, ?, ?, 'x', 'RECEIVED', '{}')\
        """;

    assertThatThrownBy(() ->
            jdbc.sql(insert)
                .params(UUID.randomUUID(), owner().getId(), location, "STRIPE", "INBOUND", null)
                .update())
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() ->
            jdbc.sql(insert)
                .params(UUID.randomUUID(), owner().getId(), location, "PAYPAL", "OUTBOUND", null)
                .update())
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void aLocationWithEvents_cannotBeDeleted() {
    UUID location = saveLocation(owner());
    saveReceived(owner(), location, "evt_%s".formatted(UUID.randomUUID()));
    JdbcClient jdbc = JdbcClient.create(dataSource);

    // What Stripe reported is payment history, so it outlives any delete (KAN-292).
    assertThatThrownBy(
            () -> jdbc.sql("delete from locations where id = ?").param(location).update())
        .isInstanceOf(DataIntegrityViolationException.class);

    assertThat(
            jdbc.sql("select count(*) from integration_events where location_id = :id")
                .param("id", location)
                .query(Long.class)
                .single())
        .isOne();
  }

  private IntegrationEvent saveReceived(Tenant tenant, UUID location, String eventId) {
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

  private UUID saveLocation(Tenant tenant) {
    return saveLocation(tenant, "main");
  }

  private UUID saveLocation(Tenant tenant, String slug) {
    return inTransaction(
        tenant,
        () ->
            locations
                .save(
                    new Location(
                        slug,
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

  private Tenant owner() {
    return tenants.owner();
  }

  private Tenant other() {
    return tenants.other();
  }
}

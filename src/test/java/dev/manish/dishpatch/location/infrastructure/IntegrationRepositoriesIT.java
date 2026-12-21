package dev.manish.dishpatch.location.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationIntegration;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.payment.domain.IntegrationEvent;
import dev.manish.dishpatch.payment.infrastructure.IntegrationEventRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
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
 * Maps location integrations and integration events against the real schema (KAN-144): JSON
 * settings and ciphertexts round trip, a redelivered webhook is refused by the database, and one
 * restaurant never sees another's rows.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class IntegrationRepositoriesIT {

  private static final String KEY = TestData.secret("pk_test_", 24);

  @Autowired private LocationIntegrationRepository integrations;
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
  void integration_roundTripsSettingsSecretsAndState() {
    UUID location = saveLocation(owner());
    inTransaction(
        owner(),
        () -> {
          LocationIntegration stripe =
              new LocationIntegration(location, IntegrationProvider.STRIPE);
          stripe.replaceSettings(Map.of("publishableKey", KEY));
          stripe.putSecret("secretKey", "AQ-secret-ciphertext");
          stripe.putSecret("webhookSecret", "AQ-webhook-ciphertext");
          stripe.enable();
          return integrations.saveAndFlush(stripe);
        });

    LocationIntegration found =
        inTransaction(
            owner(),
            () ->
                integrations
                    .findByLocationIdAndProvider(location, IntegrationProvider.STRIPE)
                    .orElseThrow());

    assertThat(found.isEnabled()).isTrue();
    assertThat(found.getSettings()).containsExactlyEntriesOf(Map.of("publishableKey", KEY));
    assertThat(found.secret("secretKey")).contains("AQ-secret-ciphertext");
    assertThat(found.secret("webhookSecret")).contains("AQ-webhook-ciphertext");
    assertThat(inTransaction(owner(), () -> integrations.findByLocationIdOrderByProvider(location)))
        .hasSize(1);
  }

  @Test
  void integration_change_raisesTheVersion() {
    UUID location = saveLocation(owner());
    long first = saveStripe(owner(), location).getVersion();

    long second =
        inTransaction(
                owner(),
                () -> {
                  LocationIntegration stripe =
                      integrations
                          .findByLocationIdAndProvider(location, IntegrationProvider.STRIPE)
                          .orElseThrow();
                  stripe.replaceSettings(Map.of("publishableKey", KEY));
                  return integrations.saveAndFlush(stripe);
                })
            .getVersion();

    assertThat(second).isGreaterThan(first);
  }

  @Test
  void secondIntegrationWithTheSameProvider_isRefused() {
    UUID location = saveLocation(owner());
    saveStripe(owner(), location);

    assertThatThrownBy(() -> saveStripe(owner(), location))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void otherTenant_seesNoIntegrationOrEvent() {
    UUID location = saveLocation(owner());
    saveStripe(owner(), location);
    IntegrationEvent event = saveReceived(owner(), location, "evt_%s".formatted(UUID.randomUUID()));

    assertThat(inTransaction(other(), () -> integrations.findByLocationIdOrderByProvider(location)))
        .isEmpty();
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
  void deletingTheLocation_removesItsIntegrationsAndEvents() {
    UUID location = saveLocation(owner());
    saveStripe(owner(), location);
    saveReceived(owner(), location, "evt_%s".formatted(UUID.randomUUID()));
    JdbcClient jdbc = JdbcClient.create(dataSource);

    jdbc.sql("delete from locations where id = ?").param(location).update();

    assertThat(
            jdbc.sql(
                    """
                    select (select count(*) from location_integrations where location_id = :id)
                      + (select count(*) from integration_events where location_id = :id)\
                    """)
                .param("id", location)
                .query(Long.class)
                .single())
        .isZero();
  }

  private LocationIntegration saveStripe(Tenant tenant, UUID location) {
    return inTransaction(
        tenant,
        () ->
            integrations.saveAndFlush(
                new LocationIntegration(location, IntegrationProvider.STRIPE)));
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

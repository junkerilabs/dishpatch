package dev.manish.dishpatch.printing.infrastructure;

import static dev.manish.dishpatch.printing.infrastructure.PrinterSightings.PLATFORM_BROKER;
import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.printing.OfflinePrinters.OfflinePrinter;
import dev.manish.dishpatch.printing.PrinterWentOffline;
import dev.manish.dishpatch.printing.domain.PrinterMessage;
import dev.manish.dishpatch.printing.domain.PrinterMessage.Type;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestLocations;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Printer messages recorded on the printer rows, across tenants (KAN-139). */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class PrinterSightingsIT {

  private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");

  @Autowired private TenantJdbc tenantJdbc;
  @Autowired private DataSource dataSource;

  private final List<Object> told = new ArrayList<>();
  private JdbcClient jdbc;
  private PrinterSightings sightings;
  private UUID tenantId;
  private UUID locationId;
  private String cpuId;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    sightings = new PrinterSightings(tenantJdbc, told::add, Clock.fixed(NOW, ZoneOffset.UTC));
    tenantId = UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(tenantId, "sightings-" + tenantId, "Sightings")
        .update();
    locationId = TestLocations.insert(jdbc, tenantId);
    cpuId = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    jdbc.sql(
            """
            insert into printers (id, tenant_id, location_id, cpu_id, name, role, claimed_at)
            values (:id, :tenantId, :locationId, :cpuId, 'Kitchen', 'KITCHEN', now())
            """)
        .param("id", UUID.randomUUID())
        .param("tenantId", tenantId)
        .param("locationId", locationId)
        .param("cpuId", cpuId)
        .update();
  }

  @Test
  void record_messageNamingTheCommandTopic_marksTheCpuIdSeen() {
    sightings.record(
        new PrinterMessage(Type.HEARTBEAT, "Prn" + cpuId, "9801", ""), PLATFORM_BROKER);

    assertThat(row())
        .containsEntry("last_seen_at", OffsetDateTime.ofInstant(NOW, ZoneOffset.UTC))
        .containsEntry("last_state", "9801")
        .containsEntry("signed_off", false);
  }

  @Test
  void isClaimed_isTrueOnlyForClaimedPrinter() {
    String unclaimed = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    jdbc.sql("update printers set claimed_at = null where cpu_id = :cpuId")
        .param("cpuId", cpuId)
        .update();
    assertThat(sightings.isClaimed(cpuId, PLATFORM_BROKER)).isFalse();

    jdbc.sql("update printers set claimed_at = now() where cpu_id = :cpuId")
        .param("cpuId", cpuId)
        .update();
    assertThat(sightings.isClaimed(cpuId, PLATFORM_BROKER)).isTrue();
    assertThat(sightings.isClaimed(unclaimed, PLATFORM_BROKER)).isFalse();
  }

  @Test
  void sender_isSharedUntilThePrinterReportsOnItsOwnTopics_thenOwn() {
    String unclaimed = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    UUID anotherLocation = UUID.randomUUID();

    assertThat(sightings.sender(cpuId, PLATFORM_BROKER))
        .isEqualTo(PrinterSenders.Sender.SHARED_TOPICS);
    assertThat(sightings.sender(unclaimed, PLATFORM_BROKER))
        .isEqualTo(PrinterSenders.Sender.UNKNOWN);

    sightings.on(anotherLocation).reportsOnOwnTopics(cpuId);
    assertThat(sightings.sender(cpuId, PLATFORM_BROKER))
        .isEqualTo(PrinterSenders.Sender.SHARED_TOPICS);

    sightings.on(PLATFORM_BROKER).reportsOnOwnTopics(cpuId);
    assertThat(sightings.on(PLATFORM_BROKER).lookup(cpuId))
        .isEqualTo(PrinterSenders.Sender.OWN_TOPICS);
    assertThat(sightings.sender(cpuId, anotherLocation)).isEqualTo(PrinterSenders.Sender.UNKNOWN);
  }

  @Test
  void record_garbledStatus_keepsTheLastGoodOne() {
    sightings.record(new PrinterMessage(Type.HEARTBEAT, cpuId, "9801", ""), PLATFORM_BROKER);
    sightings.record(new PrinterMessage(Type.PRINTED, cpuId, "zz", "ticket-1"), PLATFORM_BROKER);

    assertThat(row()).containsEntry("last_state", "9801");
  }

  @Test
  void record_offlineThenAnyMessage_signsOffThenBackOn() {
    sightings.record(new PrinterMessage(Type.HEARTBEAT, cpuId, "9800", ""), PLATFORM_BROKER);
    sightings.record(new PrinterMessage(Type.OFFLINE, cpuId, "", ""), PLATFORM_BROKER);
    assertThat(row()).containsEntry("signed_off", true).containsEntry("last_state", "9800");
    UUID printer = (UUID) row().get("id");
    // Every instance hears the same message, and only the first passes it on.
    sightings.record(new PrinterMessage(Type.OFFLINE, cpuId, "", ""), PLATFORM_BROKER);
    assertThat(told).containsExactly(new PrinterWentOffline(printer));
    assertThat(offline(tenantId, printer)).isPresent();
    assertThat(offline(UUID.randomUUID(), printer)).isEmpty();

    sightings.record(new PrinterMessage(Type.ONLINE, cpuId, "9800", ""), PLATFORM_BROKER);
    assertThat(row()).containsEntry("signed_off", false);
    assertThat(offline(tenantId, printer)).isEmpty();
  }

  @SuppressWarnings("try")
  private Optional<OfflinePrinter> offline(UUID tenant, UUID printer) {
    try (TenantContext.Scope scope = TenantContext.open(tenant)) {
      return sightings.find(printer);
    }
  }

  @Test
  void record_unknownPrinter_changesNothing() {
    sightings.record(new PrinterMessage(Type.HEARTBEAT, "NOTADDED", "9800", ""), PLATFORM_BROKER);

    assertThat(row()).containsEntry("last_seen_at", null);
  }

  /** KAN-210: a printer's status comes only from the broker its location uses. */
  @Test
  void record_fromAnotherBrokerThanThePrintersOwn_changesNothing() {
    UUID anotherLocation = TestLocations.insert(jdbc, tenantId);
    PrinterMessage heartbeat = new PrinterMessage(Type.HEARTBEAT, cpuId, "9800", "");

    // The location uses the platform's broker, so another restaurant's broker can't speak for it.
    assertThat(sightings.isClaimed(cpuId, anotherLocation)).isFalse();
    assertThat(sightings.isClaimed(cpuId, locationId)).isFalse();
    sightings.record(heartbeat, anotherLocation);
    sightings.record(heartbeat, locationId);
    assertThat(row()).containsEntry("last_seen_at", null);

    useOwnBroker(locationId);
    useOwnBroker(anotherLocation);
    assertThat(sightings.isClaimed(cpuId, PLATFORM_BROKER)).isFalse();
    assertThat(sightings.isClaimed(cpuId, anotherLocation)).isFalse();
    sightings.record(heartbeat, PLATFORM_BROKER);
    sightings.record(heartbeat, anotherLocation);
    assertThat(row()).containsEntry("last_seen_at", null);

    assertThat(sightings.isClaimed(cpuId, locationId)).isTrue();
    sightings.record(heartbeat, locationId);
    assertThat(row()).containsEntry("last_state", "9800");
    sightings.record(new PrinterMessage(Type.OFFLINE, cpuId, "", ""), anotherLocation);
    assertThat(row()).containsEntry("signed_off", false);
  }

  private void useOwnBroker(UUID location) {
    jdbc.sql(
            """
            insert into location_brokers (id, tenant_id, location_id, host, port, tls, username,
                                          password_encrypted, reply_topic, heartbeat_topic)
            values (?, ?, ?, 'mqtt.example.com', 8883, true, 'coneeko', 'ciphertext',
                    'PrintSuccess', 'heartbeat')
            """)
        .params(UUID.randomUUID(), tenantId, location)
        .update();
  }

  private Map<String, Object> row() {
    Map<String, Object> row =
        jdbc.sql("select id, last_seen_at, last_state, signed_off from printers where cpu_id = ?")
            .param(cpuId)
            .query()
            .singleRow();
    // Map.copyOf refuses nulls, so keep the driver's map but normalise the time to UTC.
    Object seen = row.get("last_seen_at");
    if (seen instanceof OffsetDateTime time) {
      row.put("last_seen_at", time.withOffsetSameInstant(ZoneOffset.UTC));
    } else if (seen instanceof java.sql.Timestamp time) {
      row.put("last_seen_at", OffsetDateTime.ofInstant(time.toInstant(), ZoneOffset.UTC));
    }
    return row;
  }
}

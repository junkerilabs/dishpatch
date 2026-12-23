package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.printing.domain.PrinterMessage;
import dev.manish.dishpatch.printing.domain.PrinterMessage.Type;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestLocations;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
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

  private JdbcClient jdbc;
  private PrinterSightings sightings;
  private UUID tenantId;
  private String cpuId;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    sightings = new PrinterSightings(tenantJdbc, Clock.fixed(NOW, ZoneOffset.UTC));
    tenantId = UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(tenantId, "sightings-" + tenantId, "Sightings")
        .update();
    UUID locationId = TestLocations.insert(jdbc, tenantId);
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
    sightings.record(new PrinterMessage(Type.HEARTBEAT, "Prn" + cpuId, "9801", ""));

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
    assertThat(sightings.isClaimed(cpuId)).isFalse();

    jdbc.sql("update printers set claimed_at = now() where cpu_id = :cpuId")
        .param("cpuId", cpuId)
        .update();
    assertThat(sightings.isClaimed(cpuId)).isTrue();
    assertThat(sightings.isClaimed(unclaimed)).isFalse();
  }

  @Test
  void record_garbledStatus_keepsTheLastGoodOne() {
    sightings.record(new PrinterMessage(Type.HEARTBEAT, cpuId, "9801", ""));
    sightings.record(new PrinterMessage(Type.PRINTED, cpuId, "zz", "ticket-1"));

    assertThat(row()).containsEntry("last_state", "9801");
  }

  @Test
  void record_offlineThenAnyMessage_signsOffThenBackOn() {
    sightings.record(new PrinterMessage(Type.HEARTBEAT, cpuId, "9800", ""));
    sightings.record(new PrinterMessage(Type.OFFLINE, cpuId, "", ""));
    assertThat(row()).containsEntry("signed_off", true).containsEntry("last_state", "9800");

    sightings.record(new PrinterMessage(Type.ONLINE, cpuId, "9800", ""));
    assertThat(row()).containsEntry("signed_off", false);
  }

  @Test
  void record_unknownPrinter_changesNothing() {
    sightings.record(new PrinterMessage(Type.HEARTBEAT, "NOTADDED", "9800", ""));

    assertThat(row()).containsEntry("last_seen_at", null);
  }

  private Map<String, Object> row() {
    Map<String, Object> row =
        jdbc.sql("select last_seen_at, last_state, signed_off from printers where cpu_id = ?")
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

package dev.manish.dishpatch.printing.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestLocations;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Printer claims that follow the broker their location uses, and the constraints behind them. */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class PrinterClaimsIT {

  @Autowired private PrinterClaims claims;
  @Autowired private DataSource dataSource;

  private JdbcClient jdbc;
  private UUID tenantId;
  private UUID locationId;
  private UUID brokerId;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    tenantId = newTenant();
    locationId = TestLocations.insert(jdbc, tenantId);
    brokerId = ownBroker(tenantId, locationId);
  }

  @Test
  void moveToOwnBroker_takesClaimsAndWaitingCodesAlong_forThisLocationOnly() {
    UUID claimed = printer(tenantId, locationId, newCpuId(), null);
    final UUID waiting = waitingPrinter(tenantId, locationId, newCpuId());
    final UUID elsewhere =
        printer(tenantId, TestLocations.insert(jdbc, tenantId), newCpuId(), null);
    UUID other = newTenant();
    final UUID anotherRestaurants =
        printer(other, TestLocations.insert(jdbc, other), newCpuId(), null);

    asTenant(() -> claims.moveToOwnBroker(locationId, brokerId));

    assertThat(row(claimed)).containsEntry("claim_broker_id", brokerId);
    assertThat(row(claimed).get("claimed_at")).isNotNull();
    assertThat(row(waiting)).containsEntry("claim_broker_id", brokerId);
    assertThat(row(elsewhere)).containsEntry("claim_broker_id", null);
    assertThat(row(anotherRestaurants)).containsEntry("claim_broker_id", null);
  }

  @Test
  void moveToOwnBroker_ofAnotherRestaurantsLocation_changesNothing() {
    UUID claimed = printer(tenantId, locationId, newCpuId(), null);

    try (TenantContext.Scope tenant = TenantContext.open(newTenant())) {
      assertThat(tenant).isNotNull();
      claims.moveToOwnBroker(locationId, brokerId);
      claims.endOnOwnBroker(locationId);
    }

    assertThat(row(claimed)).containsEntry("claim_broker_id", null);
    assertThat(row(claimed).get("claimed_at")).isNotNull();
  }

  @Test
  void endOnOwnBroker_startsThePrintersOver_andLetsTheBrokerGo() {
    String cpuId = newCpuId();
    UUID claimed = printer(tenantId, locationId, cpuId, brokerId);
    jdbc.sql(
            """
            update printers set last_seen_at = now(), last_state = '9800', signed_off = true,
              reports_on_own_topics = true where id = ?
            """)
        .param(claimed)
        .update();
    UUID other = newTenant();
    UUID otherLocation = TestLocations.insert(jdbc, other);
    final UUID anotherRestaurants =
        printer(other, otherLocation, cpuId, ownBroker(other, otherLocation));

    asTenant(() -> claims.endOnOwnBroker(locationId));

    assertThat(row(claimed))
        .containsEntry("claimed_at", null)
        .containsEntry("claim_broker_id", null)
        .containsEntry("last_seen_at", null)
        .containsEntry("last_state", null)
        .containsEntry("signed_off", false)
        .containsEntry("reports_on_own_topics", false);
    assertThat(row(anotherRestaurants).get("claimed_at")).isNotNull();
    removeBroker();
  }

  @Test
  void endWaitingCodes_forEveryRestaurantOnThePlatformsBroker_leavesOthersAlone() {
    String cpuId = newCpuId();
    UUID other = newTenant();
    UUID third = newTenant();
    UUID fourth = newTenant();
    UUID waiting = waitingPrinter(fourth, TestLocations.insert(jdbc, fourth), cpuId);
    final UUID alsoWaiting = waitingPrinter(other, TestLocations.insert(jdbc, other), cpuId);
    final UUID onOwnBroker = waitingPrinter(tenantId, locationId, cpuId);
    final UUID claimed = printer(third, TestLocations.insert(jdbc, third), cpuId, null);
    final UUID anotherPrinter =
        waitingPrinter(other, TestLocations.insert(jdbc, other), newCpuId());

    assertThat(claims.endWaitingCodes(cpuId)).isEqualTo(2);

    assertThat(row(waiting))
        .containsEntry("claim_code_hash", null)
        .containsEntry("claim_code_expires_at", null);
    assertThat(row(alsoWaiting)).containsEntry("claim_code_hash", null);
    assertThat(row(onOwnBroker)).containsEntry("claim_code_hash", "hash");
    assertThat(row(claimed).get("claimed_at")).isNotNull();
    assertThat(row(anotherPrinter)).containsEntry("claim_code_hash", "hash");
  }

  @Test
  void isClaimedOnPlatform_countsNoClaimOnAnOwnBroker() {
    String cpuId = newCpuId();
    printer(tenantId, locationId, cpuId, brokerId);
    assertThat(claims.isClaimedOnPlatform(cpuId)).isFalse();

    UUID other = newTenant();
    printer(other, TestLocations.insert(jdbc, other), cpuId, null);
    assertThat(claims.isClaimedOnPlatform(cpuId)).isTrue();
  }

  @Test
  void brokerThatClaimsStillName_cannotBeRemoved_exceptWithItsLocation() {
    printer(tenantId, locationId, newCpuId(), brokerId);

    assertThatThrownBy(this::removeBroker).isInstanceOf(DataIntegrityViolationException.class);

    assertThat(jdbc.sql("delete from locations where id = ?").param(locationId).update()).isOne();
  }

  @Test
  void claim_namingAnotherLocationsBroker_isRefused() {
    UUID elsewhere = TestLocations.insert(jdbc, tenantId);

    assertThatThrownBy(() -> printer(tenantId, elsewhere, newCpuId(), brokerId))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void oneClaimPerCpuId_countsOnlyThePlatformsBroker() {
    String cpuId = newCpuId();
    printer(tenantId, locationId, cpuId, brokerId);
    UUID owner = newTenant();
    printer(owner, TestLocations.insert(jdbc, owner), cpuId, null);
    UUID third = newTenant();

    assertThatThrownBy(() -> printer(third, TestLocations.insert(jdbc, third), cpuId, null))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  private void asTenant(Runnable work) {
    try (TenantContext.Scope tenant = TenantContext.open(tenantId)) {
      assertThat(tenant).isNotNull();
      work.run();
    }
  }

  private void removeBroker() {
    assertThat(jdbc.sql("delete from location_brokers where id = ?").param(brokerId).update())
        .isOne();
  }

  private UUID newTenant() {
    UUID id = UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, 'Claims')")
        .params(id, "printer-claims-" + id)
        .update();
    return id;
  }

  private UUID ownBroker(UUID tenant, UUID location) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            insert into location_brokers (id, tenant_id, location_id, host, port, tls, username,
                                          password_encrypted, reply_topic, heartbeat_topic)
            values (?, ?, ?, 'mqtt.example.com', 8883, true, 'coneeko', 'ciphertext',
                    'PrintSuccess', 'heartbeat')
            """)
        .params(id, tenant, location)
        .update();
    return id;
  }

  /** Adds a claimed printer; no broker means the platform's. */
  private UUID printer(UUID tenant, UUID location, String cpuId, UUID claimBroker) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            insert into printers (id, tenant_id, location_id, cpu_id, name, role, claimed_at,
                                  claim_broker_id)
            values (:id, :tenant, :location, :cpuId, 'Kitchen', 'KITCHEN', now(),
                    cast(:broker as uuid))
            """)
        .param("id", id)
        .param("tenant", tenant)
        .param("location", location)
        .param("cpuId", cpuId)
        .param("broker", claimBroker)
        .update();
    return id;
  }

  /** Adds a printer whose code has been printed but not typed in. */
  private UUID waitingPrinter(UUID tenant, UUID location, String cpuId) {
    UUID id = printer(tenant, location, cpuId, null);
    jdbc.sql(
            """
            update printers set claimed_at = null, claim_code_hash = 'hash',
              claim_code_expires_at = now() + interval '15 minutes' where id = ?
            """)
        .param(id)
        .update();
    return id;
  }

  private Map<String, Object> row(UUID printerId) {
    return jdbc.sql("select * from printers where id = ?").param(printerId).query().singleRow();
  }

  private static String newCpuId() {
    return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
  }
}

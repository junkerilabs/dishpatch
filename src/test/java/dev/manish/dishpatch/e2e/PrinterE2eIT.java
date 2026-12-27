package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.printing.domain.PrinterMessage;
import dev.manish.dishpatch.printing.infrastructure.PrinterSightings;
import dev.manish.dishpatch.support.TestLocations;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * A manager adds a location's kitchen printer, staff watch whether it can print, and the manager
 * removes it again, over real HTTP (KAN-139). The broker is not part of these tests: the printer's
 * heartbeat is handed to the same recorder the broker connection uses.
 */
class PrinterE2eIT extends ApiE2eTest {

  private static final String PRINTED_CODE = "48201937";

  @Autowired private DataSource dataSource;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private PrinterSightings sightings;

  @Test
  void manager_addsPrinter_staffSeeItsStatus_managerRemovesIt() {
    Tenant tenant = newTenant();
    String managerEmail = newEmail();
    String staffEmail = newEmail();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    final UUID managerId = saveUser(tenant, managerEmail, Role.MANAGER).getId();
    final UUID staffId = saveUser(tenant, staffEmail, Role.STAFF).getId();
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    ApiSession manager = browser(tenant);
    manager.signIn(managerEmail, PASSWORD);
    ApiSession staff = browser(tenant);
    staff.signIn(staffEmail, PASSWORD);
    String cpuId = "E2E%s".formatted(UUID.randomUUID().toString().replace("-", "").substring(0, 9));
    UUID locationId = TestLocations.insert(JdbcClient.create(dataSource), tenant.getId());
    String printers = "/api/v1/locations/%s/printers".formatted(locationId);
    manager.get(printers).expectStatus().isForbidden();
    for (UUID worker : List.of(managerId, staffId)) {
      owner
          .send(
              HttpMethod.PUT,
              "/api/v1/locations/%s/staff/%s".formatted(locationId, worker),
              null,
              headers -> {})
          .expectStatus()
          .isNoContent();
    }

    String location =
        manager
            .post(printers, Map.of("cpuId", cpuId, "name", "Kitchen", "role", "KITCHEN"))
            .expectStatus()
            .isCreated()
            .expectBody()
            .jsonPath("$.online")
            .isEqualTo(false)
            .jsonPath("$.claimed")
            .isEqualTo(false)
            .returnResult()
            .getResponseHeaders()
            .getLocation()
            .getPath();
    assertThat(location).startsWith("%s/".formatted(printers));

    staff
        .post(printers, Map.of("cpuId", "%sX".formatted(cpuId), "name", "Bar", "role", "RECEIPT"))
        .expectStatus()
        .isForbidden();

    // Until it is claimed, the printer's messages show nothing (KAN-269).
    sightings.record(
        new PrinterMessage(PrinterMessage.Type.HEARTBEAT, cpuId, "0802", ""),
        PrinterSightings.PLATFORM_BROKER);
    staff.get(location).expectStatus().isOk().expectBody().jsonPath("$.online").isEqualTo(false);
    staff.post(location + "/claim", Map.of("code", PRINTED_CODE)).expectStatus().isForbidden();
    manager
        .post(location + "/claim", Map.of("code", "00000000"))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PRINTER_CLAIM_CODE_REJECTED");
    printCode(location);
    manager
        .post(location + "/claim", Map.of("code", PRINTED_CODE))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.claimed")
        .isEqualTo(true);
    manager.post(location + "/claim-code", Map.of()).expectStatus().isEqualTo(409);

    sightings.record(
        new PrinterMessage(PrinterMessage.Type.HEARTBEAT, cpuId, "0802", ""),
        PrinterSightings.PLATFORM_BROKER);

    staff
        .get(printers)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.page.totalElements")
        .isEqualTo(1)
        .jsonPath("$.content[0].online")
        .isEqualTo(true)
        .jsonPath("$.content[0].problems[0]")
        .isEqualTo("COVER_OPEN")
        .jsonPath("$.content[0].connection")
        .isEqualTo("ETHERNET");

    manager.send(HttpMethod.DELETE, location, null, headers -> {}).expectStatus().isNoContent();
    staff.get(location).expectStatus().isNotFound();
  }

  @Test
  void anotherRestaurant_addingClaimedPrinter_learnsNothing_andCannotClaimIt() {
    String cpuId = "E2E%s".formatted(UUID.randomUUID().toString().replace("-", "").substring(0, 9));
    Manager owner = managerAtNewLocation();
    String ownersPrinter = addPrinter(owner, cpuId);
    printCode(ownersPrinter);
    owner
        .session()
        .post(ownersPrinter + "/claim", Map.of("code", PRINTED_CODE))
        .expectStatus()
        .isOk();

    Manager other = managerAtNewLocation();
    String othersPrinter = addPrinter(other, cpuId);
    // Even with the printer's code in hand, the CPU id is taken, and the answer is the same one a
    // wrong code gets.
    printCode(othersPrinter);
    other
        .session()
        .post(othersPrinter + "/claim", Map.of("code", PRINTED_CODE))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PRINTER_CLAIM_CODE_REJECTED");
    other
        .session()
        .get(othersPrinter)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.claimed")
        .isEqualTo(false);
    assertThat(
            JdbcClient.create(dataSource)
                .sql(
                    "select count(*) from audit_events where action = 'PRINTER_CLAIM_FAILED'"
                        + " and target_id = :id")
                .param("id", othersPrinter.substring(othersPrinter.lastIndexOf('/') + 1))
                .query(Long.class)
                .single())
        .isEqualTo(1);
  }

  /** A signed-in manager and the location they work at. */
  private record Manager(ApiSession session, UUID locationId) {}

  /** A manager of a new restaurant who works at its one location. */
  private Manager managerAtNewLocation() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    String managerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    UUID managerId = saveUser(tenant, managerEmail, Role.MANAGER).getId();
    UUID locationId = TestLocations.insert(JdbcClient.create(dataSource), tenant.getId());
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/locations/%s/staff/%s".formatted(locationId, managerId),
            null,
            headers -> {})
        .expectStatus()
        .isNoContent();
    ApiSession manager = browser(tenant);
    manager.signIn(managerEmail, PASSWORD);
    return new Manager(manager, locationId);
  }

  private static String addPrinter(Manager manager, String cpuId) {
    return manager
        .session()
        .post(
            "/api/v1/locations/%s/printers".formatted(manager.locationId()),
            Map.of("cpuId", cpuId, "name", "Kitchen", "role", "KITCHEN"))
        .expectStatus()
        .isCreated()
        .expectBody()
        .returnResult()
        .getResponseHeaders()
        .getLocation()
        .getPath();
  }

  /**
   * Stands in for the page the printer prints: the broker is not part of these tests, so the code
   * the printer would have printed is set directly.
   */
  private void printCode(String printer) {
    JdbcClient.create(dataSource)
        .sql(
            """
            update printers
               set claim_code_hash = :hash,
                   claim_code_expires_at = now() + interval '15 minutes',
                   claim_attempts = 0
             where id = :id
            """)
        .param("hash", passwordEncoder.encode(PRINTED_CODE))
        .param("id", UUID.fromString(printer.substring(printer.lastIndexOf('/') + 1)))
        .update();
  }
}

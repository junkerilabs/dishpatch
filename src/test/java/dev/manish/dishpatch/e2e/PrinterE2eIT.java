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

/**
 * A manager adds a location's kitchen printer, staff watch whether it can print, and the manager
 * removes it again, over real HTTP (KAN-139). The broker is not part of these tests: the printer's
 * heartbeat is handed to the same recorder the broker connection uses.
 */
class PrinterE2eIT extends ApiE2eTest {

  @Autowired private DataSource dataSource;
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
            .returnResult()
            .getResponseHeaders()
            .getLocation()
            .getPath();
    assertThat(location).startsWith("%s/".formatted(printers));

    staff
        .post(printers, Map.of("cpuId", "%sX".formatted(cpuId), "name", "Bar", "role", "RECEIPT"))
        .expectStatus()
        .isForbidden();

    sightings.record(new PrinterMessage(PrinterMessage.Type.HEARTBEAT, cpuId, "0802", ""));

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
}

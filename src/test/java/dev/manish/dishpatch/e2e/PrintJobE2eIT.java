package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.TestOrders;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestLocations;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Staff reprint an order and read its print history, and a manager prints a test page, over real
 * HTTP (KAN-141). The broker is not part of these tests, so the background jobs find printing
 * turned off and record nothing.
 */
class PrintJobE2eIT extends ApiE2eTest {

  @Autowired private DataSource dataSource;
  @Autowired private ApplicationContext beans;

  @Test
  void staffReprintOrder_managerPrintsTestPage_onlyAtTheirOwnLocation() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    String managerEmail = newEmail();
    String staffEmail = newEmail();
    String otherManagerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    UUID managerId = saveUser(tenant, managerEmail, Role.MANAGER).getId();
    UUID staffId = saveUser(tenant, staffEmail, Role.STAFF).getId();
    saveUser(tenant, otherManagerEmail, Role.MANAGER);
    ApiSession owner = signedIn(tenant, ownerEmail);
    ApiSession manager = signedIn(tenant, managerEmail);
    ApiSession staff = signedIn(tenant, staffEmail);
    ApiSession otherManager = signedIn(tenant, otherManagerEmail);
    UUID locationId = TestLocations.insert(JdbcClient.create(dataSource), tenant.getId());
    String location = "/api/v1/locations/%s".formatted(locationId);
    owner
        .send(HttpMethod.PUT, "%s/staff/%s".formatted(location, managerId), null, headers -> {})
        .expectStatus()
        .isNoContent();
    owner
        .send(HttpMethod.PUT, "%s/staff/%s".formatted(location, staffId), null, headers -> {})
        .expectStatus()
        .isNoContent();
    UUID orderId = TestOrders.place(beans, tenant.getId(), locationId, "DT-8001");
    String jobs = "%s/orders/%s/print-jobs".formatted(location, orderId);

    // Nothing prints a kitchen ticket here yet (KAN-290).
    staff
        .post(jobs, Map.of("document", "KITCHEN_TICKET"))
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("NO_PRINTER_FOR_DOCUMENT");
    staff
        .post(jobs, Map.of("document", "TEST_PAGE"))
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("VALIDATION_FAILED");
    otherManager
        .post(jobs, Map.of("document", "KITCHEN_TICKET"))
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOCATION_NOT_ASSIGNED");
    staff
        .get(jobs)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.page.totalElements")
        .isEqualTo(0);

    String printer =
        manager
            .post(
                "%s/printers".formatted(location),
                Map.of(
                    "cpuId",
                    "E2E%s"
                        .formatted(UUID.randomUUID().toString().replace("-", "").substring(0, 9)),
                    "name",
                    "Counter",
                    "role",
                    "RECEIPT"))
            .expectStatus()
            .isCreated()
            .returnResult()
            .getResponseHeaders()
            .getLocation()
            .getPath();

    staff.post("%s/test-print".formatted(printer), null).expectStatus().isForbidden();
    // A printer prints test pages only once claimed with the code it printed (KAN-269).
    manager.post("%s/test-print".formatted(printer), null).expectStatus().isEqualTo(409);
    JdbcClient.create(dataSource)
        .sql("update printers set claimed_at = now() where id = :id")
        .param("id", UUID.fromString(printer.substring(printer.lastIndexOf('/') + 1)))
        .update();
    manager.post("%s/test-print".formatted(printer), null).expectStatus().isAccepted();
    // The location's only printer prints every document, whatever its role.
    staff.post(jobs, Map.of("document", "KITCHEN_TICKET")).expectStatus().isAccepted();
    manager
        .post("%s/printers/%s/test-print".formatted(location, UUID.randomUUID()), null)
        .expectStatus()
        .isNotFound();
  }

  private ApiSession signedIn(Tenant tenant, String email) {
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }
}

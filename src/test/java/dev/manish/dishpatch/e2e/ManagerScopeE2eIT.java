package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/** What a manager sees and changes stays within their own locations (KAN-276). */
class ManagerScopeE2eIT extends ApiE2eTest {

  @Autowired private DataSource dataSource;

  @Test
  void manager_managesPeopleAndReadsBilling_onlyAtTheirOwnLocations() {
    Tenant tenant = newTenant();
    JdbcClient jdbc = JdbcClient.create(dataSource);
    final UUID mine = TestLocations.insert(jdbc, tenant.getId());
    final UUID elsewhere = TestLocations.insert(jdbc, tenant.getId());
    String managerEmail = newEmail();
    UUID managerId = saveUser(tenant, managerEmail, Role.MANAGER).getId();
    TestStaff.assign(jdbc, tenant.getId(), managerId, mine);
    UUID colleague = saveUser(tenant, newEmail(), Role.STAFF).getId();
    TestStaff.assign(jdbc, tenant.getId(), colleague, mine);
    final UUID stranger = saveUser(tenant, newEmail(), Role.STAFF).getId();
    TestStaff.assign(jdbc, tenant.getId(), stranger, elsewhere);
    final UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    ApiSession manager = browser(tenant);
    manager.signIn(managerEmail, PASSWORD);

    manager
        .get("/api/v1/admin/users")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.page.totalElements")
        .isEqualTo(2);
    manager.get("/api/v1/admin/users/%s".formatted(stranger)).expectStatus().isNotFound();
    disable(manager, customer).expectStatus().isNotFound();
    disable(manager, colleague).expectStatus().isOk();
    manager
        .get("/api/v1/admin/billing")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.page.totalElements")
        .isEqualTo(1)
        .jsonPath("$.content[0].locationId")
        .isEqualTo(mine.toString());
  }

  private static ResponseSpec disable(ApiSession caller, UUID userId) {
    return caller.send(
        HttpMethod.PUT,
        "/api/v1/admin/users/%s/status".formatted(userId),
        Map.of("status", "DISABLED"),
        headers -> {});
  }
}

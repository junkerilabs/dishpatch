package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestLocations;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * A manager reads a location's default print settings and changes them, over real HTTP (KAN-140).
 */
class PrinterSettingsE2eIT extends ApiE2eTest {

  @Autowired private DataSource dataSource;

  @Test
  void manager_readsTheDefaults_thenTurnsOnKitchenTickets() {
    Tenant tenant = newTenant();
    String email = newEmail();
    final UUID managerId = saveUser(tenant, email, Role.MANAGER).getId();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);
    UUID locationId = TestLocations.insert(JdbcClient.create(dataSource), tenant.getId());
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/locations/%s/staff/%s".formatted(locationId, managerId),
            null,
            headers -> {})
        .expectStatus()
        .isNoContent();
    String settings = "/api/v1/locations/%s/printer-settings".formatted(locationId);

    manager
        .get(settings)
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"0\"")
        .expectBody()
        .jsonPath("$.kitchenCopies")
        .isEqualTo(0);

    Map<String, Object> changed =
        Map.of(
            "autoPrint",
            "ON_ACCEPTED",
            "customerCopies",
            1,
            "kitchenCopies",
            2,
            "charset",
            "ASCII",
            "codeTable",
            16,
            "receipt",
            Map.of(
                "headerText",
                "",
                "footerText",
                "",
                "fullCustomerName",
                false,
                "largeItems",
                true,
                "hiddenSections",
                List.of()));
    manager
        .send(HttpMethod.PUT, settings, changed, headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"1\"");

    manager
        .get(settings)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.kitchenCopies")
        .isEqualTo(2)
        .jsonPath("$.autoPrint")
        .isEqualTo("ON_ACCEPTED");
  }
}

package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestLocations;
import java.time.LocalDate;
import java.time.ZoneOffset;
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
 * An owner turns the loyalty program on for one location and a manager reads the settings and the
 * numbers, over real HTTP (KAN-126).
 */
class LoyaltySettingsE2eIT extends ApiE2eTest {

  private static final String SETTINGS = "/api/v1/loyalty/settings";

  @Autowired private DataSource dataSource;

  @Test
  void owner_turnsTheProgramOn_andManagerReadsSettingsAndNumbers() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    String managerEmail = newEmail();
    saveUser(tenant, managerEmail, Role.MANAGER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    ApiSession manager = browser(tenant);
    manager.signIn(managerEmail, PASSWORD);
    UUID location = TestLocations.insert(JdbcClient.create(dataSource), tenant.getId());

    owner
        .get(SETTINGS)
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"0\"")
        .expectBody()
        .jsonPath("$.enabled")
        .isEqualTo(false);

    owner
        .send(
            HttpMethod.PUT,
            SETTINGS,
            settings(List.of(location.toString())),
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"1\"");

    manager
        .get(SETTINGS)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.enabled")
        .isEqualTo(true)
        .jsonPath("$.pointsPerDollar")
        .isEqualTo("2.00")
        .jsonPath("$.locationIds[0]")
        .isEqualTo(location.toString());
    manager
        .send(HttpMethod.PUT, SETTINGS, settings(List.of()), headers -> headers.setIfMatch("\"1\""))
        .expectStatus()
        .isForbidden();
    owner
        .send(HttpMethod.PUT, SETTINGS, settings(List.of()), headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isEqualTo(412);

    String today = LocalDate.now(ZoneOffset.UTC).toString();
    manager
        .get("/api/v1/loyalty/stats?from=%s&to=%s&timeZone=UTC".formatted(today, today))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.issued")
        .isEqualTo(0)
        .jsonPath("$.outstandingPoints")
        .isEqualTo(0)
        .jsonPath("$.days")
        .isEmpty();
  }

  private static Map<String, Object> settings(List<String> locationIds) {
    return Map.ofEntries(
        Map.entry("enabled", true),
        Map.entry("pointsPerDollar", "2.00"),
        Map.entry("pointsDiscountEnabled", true),
        Map.entry("redeemPoints", 100),
        Map.entry("redeemValue", "5.00"),
        Map.entry("minRedeemPoints", 100),
        Map.entry("maxRedeemPercent", 50),
        Map.entry("signupBonus", 0),
        Map.entry("tiersEnabled", false),
        Map.entry("tierWindowMonths", 12),
        Map.entry("expiryEnabled", false),
        Map.entry("expiryMonths", 12),
        Map.entry("locationIds", locationIds));
  }
}

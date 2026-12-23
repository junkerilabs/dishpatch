package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestStaff;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Delivery zones and the storefront's delivery check over real HTTP (KAN-79). */
class DeliveryE2eIT extends ApiE2eTest {

  @Autowired private LocationRepository locations;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;

  @Test
  void manager_drawsZone_andVisitorLearnsTheDeliveryFee() {
    Tenant tenant = newTenant();
    String email = newEmail();
    UUID managerId = saveUser(tenant, email, Role.MANAGER).getId();
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);
    UUID id = saveDeliveringLocation(tenant);
    TestStaff.assign(JdbcClient.create(dataSource), tenant.getId(), managerId, id);

    manager
        .post(
            "/api/v1/admin/locations/%s/delivery-zones".formatted(id),
            Map.of(
                "name", "Downtown",
                "kind", "AREA",
                "deliveryFee", "2.50",
                "boundary",
                    List.of(
                        Map.of("latitude", 30.26, "longitude", -97.75),
                        Map.of("latitude", 30.26, "longitude", -97.73),
                        Map.of("latitude", 30.28, "longitude", -97.73),
                        Map.of("latitude", 30.28, "longitude", -97.75))))
        .expectStatus()
        .isCreated();

    browser(tenant)
        .post(
            "/api/v1/locations/%s/delivery-check".formatted(id),
            Map.of("point", Map.of("latitude", 30.27, "longitude", -97.74)))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.deliverable")
        .isEqualTo(true)
        .jsonPath("$.zone.name")
        .isEqualTo("Downtown")
        .jsonPath("$.deliveryFee.amount")
        .isEqualTo("2.50");
    browser(tenant)
        .post(
            "/api/v1/locations/%s/delivery-check".formatted(id),
            Map.of("point", Map.of("latitude", 30.40, "longitude", -97.74)))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.reason")
        .isEqualTo("OUTSIDE_DELIVERY_ZONES");
  }

  @Test
  void visitor_unknownLocationAddressCheck_isNotFoundBeforeAnyLookup() {
    Tenant tenant = newTenant();

    // No Google key is configured in tests, so a lookup would answer 503; 404 proves the
    // location is validated before geocoding spends quota or stores the address (KAN-266).
    browser(tenant)
        .post(
            "/api/v1/locations/%s/delivery-check".formatted(UUID.randomUUID()),
            Map.of(
                "address",
                Map.of(
                    "line1", "1 Congress Ave",
                    "city", "Austin",
                    "region", "TX",
                    "postalCode", "78701",
                    "countryCode", "US")))
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("NOT_FOUND");
  }

  private UUID saveDeliveringLocation(Tenant tenant) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              Location location =
                  new Location(
                      "main",
                      "Main",
                      new PostalAddress("1 Congress Ave", null, "Austin", "TX", "78701", "US"),
                      "+15125550123",
                      ZoneId.of("America/Chicago"),
                      Currency.getInstance("USD"),
                      "M-");
              BigDecimal zero = new BigDecimal("0.00");
              location.changeOrderingRules(
                  new OrderingRules(
                      new BigDecimal("0.08250"),
                      zero,
                      new BigDecimal("4.00"),
                      new BigDecimal("10.00"),
                      null,
                      null,
                      30,
                      null,
                      null,
                      30,
                      true,
                      true));
              return locations.save(location).getId();
            }));
  }
}

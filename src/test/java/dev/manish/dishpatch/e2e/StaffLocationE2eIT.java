package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Owners give staff members and managers their locations over real HTTP, and the signed-in user
 * sees theirs on their profile at once (KAN-77, BR-007).
 */
class StaffLocationE2eIT extends ApiE2eTest {

  @Autowired private LocationRepository locations;
  @Autowired private TransactionTemplate transactions;

  @Test
  void owner_assignsManager_whoSeesTheLocationOnTheirProfile_untilItIsRemoved() {
    Tenant tenant = newTenant();
    final UUID location = saveLocation(tenant);
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    String managerEmail = newEmail();
    UUID manager = saveUser(tenant, managerEmail, Role.MANAGER).getId();
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    ApiSession signedInManager = browser(tenant);
    signedInManager.signIn(managerEmail, PASSWORD);

    send(owner, HttpMethod.PUT, staffPath(location, manager)).expectStatus().isNoContent();
    send(owner, HttpMethod.PUT, staffPath(location, manager)).expectStatus().isNoContent();

    owner
        .get("/api/v1/locations/%s/staff".formatted(location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.page.totalElements")
        .isEqualTo(1)
        .jsonPath("$.content[0].userId")
        .isEqualTo(manager.toString())
        .jsonPath("$.content[0].email")
        .isEqualTo(managerEmail);
    owner
        .get("/api/v1/users/%s/locations".formatted(manager))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.locationIds[0]")
        .isEqualTo(location.toString());
    signedInManager
        .get("/api/v1/me")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.managedLocationIds[0]")
        .isEqualTo(location.toString());

    send(owner, HttpMethod.DELETE, staffPath(location, manager)).expectStatus().isNoContent();

    signedInManager
        .get("/api/v1/me")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.managedLocationIds.length()")
        .isEqualTo(0);
  }

  @Test
  void staffList_staysInNameOrder_whateverSortIsAskedFor() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant);
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    // Both have the same name, so the older account comes first.
    UUID first = saveUser(tenant, newEmail(), Role.STAFF).getId();
    UUID second = saveUser(tenant, newEmail(), Role.STAFF).getId();
    send(owner, HttpMethod.PUT, staffPath(location, second)).expectStatus().isNoContent();
    send(owner, HttpMethod.PUT, staffPath(location, first)).expectStatus().isNoContent();

    for (String sort : List.of("userId,desc", "nonsense", "passwordHash", "id nulls first")) {
      owner
          .get("/api/v1/locations/%s/staff?sort=%s".formatted(location, sort))
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.content[0].userId")
          .isEqualTo(first.toString())
          .jsonPath("$.content[1].userId")
          .isEqualTo(second.toString());
    }
  }

  @Test
  void manager_cannotAssignThemselves() {
    Tenant tenant = newTenant();
    final UUID location = saveLocation(tenant);
    String managerEmail = newEmail();
    UUID manager = saveUser(tenant, managerEmail, Role.MANAGER).getId();
    ApiSession signedInManager = browser(tenant);
    signedInManager.signIn(managerEmail, PASSWORD);

    send(signedInManager, HttpMethod.PUT, staffPath(location, manager))
        .expectStatus()
        .isForbidden();
  }

  @Test
  void owner_cannotAssignAnotherOwner_orAnUnknownLocation() {
    Tenant tenant = newTenant();
    final UUID location = saveLocation(tenant);
    String ownerEmail = newEmail();
    UUID ownerId = saveUser(tenant, ownerEmail, Role.OWNER).getId();
    UUID staff = saveUser(tenant, newEmail(), Role.STAFF).getId();
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);

    send(owner, HttpMethod.PUT, staffPath(location, ownerId))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("NOT_LOCATION_STAFF");
    send(owner, HttpMethod.PUT, staffPath(UUID.randomUUID(), staff))
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("NOT_FOUND");
  }

  private static ResponseSpec send(ApiSession session, HttpMethod method, String path) {
    return session.send(method, path, null, headers -> {});
  }

  private static String staffPath(UUID location, UUID user) {
    return "/api/v1/locations/%s/staff/%s".formatted(location, user);
  }

  private UUID saveLocation(Tenant tenant) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status ->
                locations
                    .save(
                        new Location(
                            "main",
                            "Main Street",
                            new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
                            "+12125550123",
                            ZoneId.of("America/New_York"),
                            Currency.getInstance("USD"),
                            "MS-"))
                    .getId()));
  }
}

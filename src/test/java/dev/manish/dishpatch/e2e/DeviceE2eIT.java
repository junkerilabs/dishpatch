package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/** A manager pairs a till, which then signs in as itself until someone unpairs it (KAN-362). */
class DeviceE2eIT extends ApiE2eTest {

  private static final String SIGN_IN = "/api/v1/auth/device";
  private static final String THIS_DEVICE = "/api/v1/device";

  @Autowired private SchemaOwner schemaOwner;

  private Tenant tenant;
  private UUID location;
  private ApiSession owner;

  @BeforeEach
  void openRestaurant() {
    tenant = newTenant();
    location = TestLocations.insert(schemaOwner.jdbc(), tenant.getId());
    owner = signedIn(tenant, Role.OWNER, null);
  }

  @Test
  void pairedTill_readsItsOwnLocationAndMenu_andNothingElse() {
    ApiSession till = signedInDevice(pair(owner, location, "Front counter", "TILL"));
    UUID elsewhere = TestLocations.insert(schemaOwner.jdbc(), tenant.getId());

    till.get(THIS_DEVICE)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.name")
        .isEqualTo("Front counter")
        .jsonPath("$.kind")
        .isEqualTo("TILL")
        .jsonPath("$.locationId")
        .isEqualTo(location.toString());
    till.get(locationPath(location)).expectStatus().isOk();
    till.get(locationPath(location) + "/menu").expectStatus().isOk();

    till.get(locationPath(elsewhere)).expectStatus().isForbidden();
    till.get(locationPath(elsewhere) + "/menu").expectStatus().isForbidden();
    till.get("/api/v1/orders").expectStatus().isForbidden();
    till.get("/api/v1/me").expectStatus().isForbidden();
    till.get("/api/v1/locations").expectStatus().isForbidden();
  }

  @Test
  void kitchenScreen_doesNotOpenWhatOnlyTillsDo() {
    ApiSession screen = signedInDevice(pair(owner, location, "Grill", "KITCHEN"));

    screen.get(THIS_DEVICE).expectStatus().isOk();
    screen.get(locationPath(location)).expectStatus().isOk();
    screen.get(locationPath(location) + "/menu").expectStatus().isOk();
    screen.get(THIS_DEVICE + "/staff").expectStatus().isForbidden();
  }

  @Test
  void deviceLeftOnForWeeks_staysSignedIn_untilItIsUnpaired() {
    Pairing pairing = pair(owner, location, "Front counter", "TILL");
    final ApiSession till = signedInDevice(pairing);
    schemaOwner
        .jdbc()
        .sql(
            """
            update devices set created_at = now() - interval '30 days',
             last_seen_at = now() - interval '8 days' where id = :id
            """)
        .param("id", pairing.id())
        .update();

    signIn(browser(tenant), pairing.credential()).expectStatus().isOk();
    owner
        .get(devicesPath(location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].pairedByName")
        .isEqualTo("Ana")
        .jsonPath("$.content[0].lastSeenAt")
        .value(
            String.class,
            seen -> assertThat(Instant.parse(seen)).isAfter(Instant.now().minusSeconds(3600)));

    unpair(owner, location, pairing.id()).expectStatus().isNoContent();

    refusedAsUnpaired(till.get(THIS_DEVICE));
    refusedAsUnpaired(signIn(browser(tenant), pairing.credential()));
    unpair(owner, location, pairing.id()).expectStatus().isNotFound();
    owner.get(devicesPath(location)).expectBody().jsonPath("$.content.length()").isEqualTo(0);
  }

  @Test
  void pairingAndUnpairing_areInTheAuditLog() {
    Pairing pairing = pair(owner, location, "Front counter", "TILL");
    unpair(owner, location, pairing.id()).expectStatus().isNoContent();

    for (String action : new String[] {"DEVICE_PAIRED", "DEVICE_UNPAIRED"}) {
      owner
          .get("/api/v1/audit-events?action=" + action)
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.content.length()")
          .isEqualTo(1)
          .jsonPath("$.content[0].targetId")
          .isEqualTo(pairing.id().toString())
          .jsonPath("$.content[0].actorType")
          .isEqualTo("USER");
    }
  }

  @Test
  void manager_pairsOnlyAtTheirOwnLocations_andStaffNowhere() {
    UUID elsewhere = TestLocations.insert(schemaOwner.jdbc(), tenant.getId());
    ApiSession manager = signedIn(tenant, Role.MANAGER, location);

    Pairing pairing = pair(manager, location, "Bar", "TILL");
    postPair(manager, elsewhere, "Bar", "TILL")
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOCATION_NOT_ASSIGNED");
    manager.get(devicesPath(elsewhere)).expectStatus().isForbidden();
    // The device is at the other location, so its id opens nothing here.
    unpair(owner, elsewhere, pairing.id()).expectStatus().isNotFound();

    postPair(signedIn(tenant, Role.STAFF, location), location, "Bar", "TILL")
        .expectStatus()
        .isForbidden();
  }

  @Test
  void deviceOfOneRestaurant_isUnknownInAnother() {
    Pairing pairing = pair(owner, location, "Front counter", "TILL");
    Tenant other = newTenant();
    ApiSession otherOwner = signedIn(other, Role.OWNER, null);

    refusedAsUnpaired(signIn(browser(other), pairing.credential()));
    unpair(otherOwner, location, pairing.id()).expectStatus().isNotFound();
    postPair(otherOwner, location, "Front counter", "TILL").expectStatus().isNotFound();
  }

  @Test
  void signIn_isRefused_withUnknownCredential_andWhileTheLocationIsArchived() {
    Pairing pairing = pair(owner, location, "Front counter", "TILL");

    refusedAsUnpaired(signIn(browser(tenant), "not-a-credential"));
    TestLocations.archive(schemaOwner.jdbc(), location);
    refusedAsUnpaired(signIn(browser(tenant), pairing.credential()));
  }

  /** A till's app holds no cookies, so it has no CSRF token to send. */
  @Test
  void signIn_needsNoCookies() {
    Pairing pairing = pair(owner, location, "Front counter", "TILL");

    client
        .post()
        .uri(SIGN_IN)
        .header("X-Tenant", tenant.getSlug())
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("credential", pairing.credential()))
        .exchange()
        .expectStatus()
        .isOk();
  }

  @Test
  void pair_refusesMissingNameAndUnknownKind() {
    postPair(owner, location, " ", "TILL").expectStatus().isBadRequest();
    postPair(owner, location, "Front counter", "PRINTER").expectStatus().isBadRequest();
    postPair(owner, location, "Front\u0000counter", "TILL").expectStatus().isBadRequest();
  }

  private ApiSession signedIn(Tenant restaurant, Role role, UUID worksAt) {
    String email = newEmail();
    UUID user = saveUser(restaurant, email, role).getId();
    if (worksAt != null) {
      TestStaff.assign(schemaOwner.jdbc(), restaurant.getId(), user, worksAt);
    }
    ApiSession session = browser(restaurant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private ApiSession signedInDevice(Pairing pairing) {
    ApiSession device = browser(tenant);
    signIn(device, pairing.credential()).expectStatus().isOk();
    return device;
  }

  private static Pairing pair(ApiSession session, UUID location, String name, String kind) {
    Map<?, ?> answer =
        postPair(session, location, name, kind)
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody();
    UUID id = UUID.fromString((String) ((Map<?, ?>) answer.get("device")).get("id"));
    return new Pairing(id, (String) answer.get("credential"));
  }

  private static ResponseSpec postPair(
      ApiSession session, UUID location, String name, String kind) {
    return session.post(devicesPath(location), Map.of("name", name, "kind", kind));
  }

  private static ResponseSpec unpair(ApiSession session, UUID location, UUID device) {
    return session.send(
        HttpMethod.DELETE, devicesPath(location) + "/" + device, null, headers -> {});
  }

  private static ResponseSpec signIn(ApiSession session, String credential) {
    return session.post(SIGN_IN, Map.of("credential", credential));
  }

  private static void refusedAsUnpaired(ResponseSpec response) {
    response
        .expectStatus()
        .isUnauthorized()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("DEVICE_NOT_PAIRED");
  }

  private static String locationPath(UUID location) {
    return "/api/v1/locations/" + location;
  }

  private static String devicesPath(UUID location) {
    return "/api/v1/admin/locations/%s/devices".formatted(location);
  }

  private record Pairing(UUID id, String credential) {}
}

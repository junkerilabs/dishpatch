package dev.manish.dishpatch.e2e;

import static dev.manish.dishpatch.support.OpenApiContract.conformsToContract;
import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.application.ExpiredTokenCleanup.ExpiredTokens;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestExtras;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/** A manager pairs a till, which then signs in as itself until someone unpairs it (KAN-362). */
class DeviceE2eIT extends ApiE2eTest {

  private static final String SIGN_IN = "/api/v1/auth/device";
  private static final String PAIRING = "/api/v1/auth/device/pairing";
  private static final String LOOKUP = "/api/v1/restaurant-lookup";
  private static final String THIS_DEVICE = "/api/v1/device";

  @Autowired private SchemaOwner schemaOwner;
  @Autowired private ExpiredTokens expiredTokens;
  @Autowired private AccessTokenIssuer tokens;

  private Tenant tenant;
  private UUID location;
  private ApiSession owner;

  @BeforeEach
  void openRestaurant() {
    tenant = newTenant();
    location = TestLocations.insert(schemaOwner.jdbc(), tenant.getId());
    TestExtras.turnOn(schemaOwner.jdbc(), location);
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

  /** A tablet's app holds no cookies, so it has no CSRF token to send. */
  @Test
  void codeFromTheAdmin_pairsOneDevice_withNoPasswordAndNoCookie() {
    String code = makeCode(owner, location, "Wok line", "KITCHEN");
    assertThat(code).matches("[2-9A-HJ-NP-Z]{5}-[2-9A-HJ-NP-Z]{5}");

    // Typed as people do: no dash, small letters, a space.
    String typed = " " + code.replace("-", " ").toLowerCase(Locale.ROOT);
    Pairing pairing =
        pairingIn(
            client
                .post()
                .uri(PAIRING)
                .header("X-Tenant", tenant.getSlug())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("code", typed))
                .exchange());

    signedInDevice(pairing)
        .get(THIS_DEVICE)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.name")
        .isEqualTo("Wok line")
        .jsonPath("$.kind")
        .isEqualTo("KITCHEN")
        .jsonPath("$.locationId")
        .isEqualTo(location.toString())
        .jsonPath("$.pairedByName")
        .isEqualTo("Ana");
    refusedCode(typeCode(tenant, code));
  }

  /** Nobody types the restaurant's address: the code says which one, and then pairs there. */
  @Test
  void codeAlone_findsTheRestaurantThatMadeIt_andStillPairs() {
    Tenant other = newTenant();
    UUID otherLocation = TestLocations.insert(schemaOwner.jdbc(), other.getId());
    TestExtras.turnOn(schemaOwner.jdbc(), otherLocation);
    final String code = makeCode(owner, location, "Wok line", "KITCHEN");
    String otherCode =
        makeCode(signedIn(other, Role.OWNER, null), otherLocation, "Front counter", "TILL");

    foundBy(code.replace("-", " ").toLowerCase(Locale.ROOT), tenant);
    foundBy(otherCode, other);
    pairingIn(typeCode(tenant, code));

    refusedCode(lookUp(code));
    foundBy(otherCode, other);
  }

  @Test
  void codeAlone_findsNothing_whenWrongOrTooOld_orItsRestaurantIsNotServed() {
    refusedCode(lookUp("22222-22222"));
    lookUp(" ").expectStatus().isBadRequest();

    String code = makeCode(owner, location, "Wok line", "KITCHEN");
    setStatus("SUSPENDED");
    lookUp(code)
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("TENANT_SUSPENDED");
    setStatus("ACTIVE");
    foundBy(code, tenant);

    schemaOwner
        .jdbc()
        .sql("update device_pairing_codes set expires_at = now() where tenant_id = :id")
        .param("id", tenant.getId())
        .update();
    refusedCode(lookUp(code));
  }

  /** So rare that it is only refused: a device must never land in the wrong restaurant. */
  @Test
  void codeAlone_findsNothing_whenTwoRestaurantsDrewTheSameOne() {
    Tenant other = newTenant();
    UUID otherLocation = TestLocations.insert(schemaOwner.jdbc(), other.getId());
    TestExtras.turnOn(schemaOwner.jdbc(), otherLocation);
    String code = makeCode(owner, location, "Wok line", "KITCHEN");
    makeCode(signedIn(other, Role.OWNER, null), otherLocation, "Front counter", "TILL");
    schemaOwner
        .jdbc()
        .sql(
            """
            update device_pairing_codes set code_hash =
             (select code_hash from device_pairing_codes where tenant_id = :id)
             where tenant_id = :other
            """)
        .param("id", tenant.getId())
        .param("other", other.getId())
        .update();

    refusedCode(lookUp(code));
    pairingIn(typeCode(tenant, code));
    foundBy(code, other);
  }

  @Test
  void codeTypedOnTwoDevicesAtOnce_pairsOne() {
    String code = makeCode(owner, location, "Wok line", "KITCHEN");

    List<Future<Integer>> answers;
    try (ExecutorService devices = Executors.newVirtualThreadPerTaskExecutor()) {
      answers =
          Stream.generate(() -> devices.submit(() -> statusOf(typeCode(tenant, code))))
              .limit(5)
              .toList();
    }

    assertThat(answers).extracting(Future::resultNow).containsOnlyOnce(201);
  }

  @Test
  void code_isRefused_whenWrong_tooOld_orOfAnotherRestaurant() {
    refusedCode(typeCode(tenant, "2222-2222"));

    String code = makeCode(owner, location, "Wok line", "KITCHEN");
    refusedCode(typeCode(newTenant(), code));
    schemaOwner
        .jdbc()
        .sql("update device_pairing_codes set expires_at = now() where tenant_id = :id")
        .param("id", tenant.getId())
        .update();
    refusedCode(typeCode(tenant, code));
    assertThat(codesKept()).isEqualTo(1);

    expiredTokens.removeExpiredBefore(Instant.now());

    assertThat(codesKept()).isZero();
    typeCode(tenant, " ").expectStatus().isBadRequest();
  }

  @Test
  void code_isRefused_onceItsMakerMayNotPairDevices_orItsLocationIsArchived() {
    String email = newEmail();
    UUID managerId = saveUser(tenant, email, Role.MANAGER).getId();
    TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), managerId, location);
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);
    final String ofManager = makeCode(manager, location, "Wok line", "KITCHEN");
    final String ofOwner = makeCode(owner, location, "Pass", "KITCHEN");

    schemaOwner
        .jdbc()
        .sql("update users set status = 'DISABLED' where id = :id")
        .param("id", managerId)
        .update();
    refusedCode(typeCode(tenant, ofManager));

    TestLocations.archive(schemaOwner.jdbc(), location);
    refusedCode(typeCode(tenant, ofOwner));
  }

  @Test
  void fullLocation_getsNoMoreDevices_untilOneIsUnpaired() {
    final String code = makeCode(owner, location, "Pass", "KITCHEN");
    final Pairing first = pair(owner, location, "Front counter", "TILL");
    pair(owner, location, "Bar", "TILL");
    pair(owner, location, "Wok line", "KITCHEN");
    pair(owner, location, "Takeout", "TILL");
    pair(owner, location, "Fry line", "KITCHEN");
    allows(owner, 5, 5);

    refusedAsFull(postPair(owner, location, "Patio", "TILL"));
    refusedAsFull(postCode(owner, location, "Patio", "TILL"));
    refusedAsFull(typeCode(tenant, code));
    // Another location of the restaurant has room of its own.
    UUID other = TestLocations.insert(schemaOwner.jdbc(), tenant.getId());
    TestExtras.turnOn(schemaOwner.jdbc(), other);
    pair(owner, other, "Bar", "TILL");

    unpair(owner, location, first.id()).expectStatus().isNoContent();
    allows(owner, 5, 4);
    // The refusal didn't use the code up.
    pairingIn(typeCode(tenant, code));
    allows(owner, 5, 5);
  }

  /** The programs that bring orders from outside are not tills or screens (KAN-433). */
  @Test
  void programs_takeNoPlaceInTheLimit_andOneLocationHasOneOfEachKind() {
    pair(owner, location, "Front counter", "TILL");
    pair(owner, location, "Bar", "TILL");
    pair(owner, location, "Wok line", "KITCHEN");
    pair(owner, location, "Takeout", "TILL");
    pair(owner, location, "Fry line", "KITCHEN");

    final Pairing link = pair(owner, location, "Old till", "TILL_LINK");
    pair(owner, location, "Order emails", "ORDER_READER");

    allows(owner, 5, 5);
    refusedWith(postPair(owner, location, "Old till", "TILL_LINK"), "PROGRAM_ALREADY_PAIRED");
    refusedWith(postCode(owner, location, "Old till", "TILL_LINK"), "PROGRAM_ALREADY_PAIRED");
    unpair(owner, location, link.id()).expectStatus().isNoContent();
    pair(owner, location, "Old till", "TILL_LINK");
  }

  @Test
  void lastPlace_goesToOneOfManyDevicesPairedAtOnce() {
    pair(owner, location, "Front counter", "TILL");
    pair(owner, location, "Bar", "TILL");
    pair(owner, location, "Takeout", "TILL");
    pair(owner, location, "Fry line", "KITCHEN");
    List<String> codes =
        Stream.generate(() -> makeCode(owner, location, "Wok line", "KITCHEN")).limit(6).toList();
    List<Future<Integer>> answers;
    try (ExecutorService devices = Executors.newVirtualThreadPerTaskExecutor()) {
      answers =
          codes.stream()
              .map(code -> devices.submit(() -> statusOf(typeCode(tenant, code))))
              .toList();
    }
    assertThat(answers).extracting(Future::resultNow).containsOnly(201, 409).containsOnlyOnce(201);
    allows(owner, 5, 5);
  }

  @Test
  void operatorChangesTheLimit_andPairedDevicesStayWhenItIsLowered() {
    ApiSession operator = operator("OPERATOR", "OPERATOR_ADMIN");
    String path = platformLimitPath(tenant.getId(), location);
    final Pairing till = pair(owner, location, "Front counter", "TILL");
    pair(owner, location, "Bar", "TILL");

    limited(operator.send(HttpMethod.PUT, path, Map.of("limit", 1), headers -> {}), 1, 2);
    limited(operator.get(path), 1, 2);
    allows(owner, 1, 2);
    refusedAsFull(postPair(owner, location, "Patio", "TILL"));
    signIn(browser(tenant), till.credential()).expectStatus().isOk();

    limited(operator.send(HttpMethod.PUT, path, Map.of("limit", 8), headers -> {}), 8, 2);
    pair(owner, location, "Patio", "TILL");
    pair(owner, location, "Wok line", "KITCHEN");

    owner
        .get("/api/v1/audit-events?action=DEVICE_LIMIT_CHANGED")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(2)
        .jsonPath("$.content[0].actorType")
        .isEqualTo("OPERATOR")
        .jsonPath("$.content[0].targetId")
        .isEqualTo(location.toString());
    assertThat(
            schemaOwner
                .jdbc()
                .sql(
                    """
                    select detail from audit_events
                     where tenant_id = :id and action = 'DEVICE_LIMIT_CHANGED'
                    """)
                .param("id", tenant.getId())
                .query(String.class)
                .list())
        .containsExactlyInAnyOrder("Devices: 5 to 1", "Devices: 1 to 8");
  }

  @Test
  void limit_isRefused_whenSenseless_orForAnotherRestaurantsLocation() {
    ApiSession operator = operator("OPERATOR", "OPERATOR_ADMIN");
    String path = platformLimitPath(tenant.getId(), location);
    for (int limit : new int[] {-1, 201}) {
      operator
          .send(HttpMethod.PUT, path, Map.of("limit", limit), headers -> {})
          .expectStatus()
          .isBadRequest();
    }
    String elsewhere = platformLimitPath(newTenant().getId(), location);
    operator.get(elsewhere).expectStatus().isNotFound();
    operator
        .send(HttpMethod.PUT, elsewhere, Map.of("limit", 9), headers -> {})
        .expectStatus()
        .isNotFound();
    owner
        .send(HttpMethod.PUT, path, Map.of("limit", 9), headers -> {})
        .expectStatus()
        .isUnauthorized();
    allows(owner, 5, 0);
  }

  @Test
  void codesAreMade_onlyByManagersAtTheirOwnLocations() {
    UUID elsewhere = TestLocations.insert(schemaOwner.jdbc(), tenant.getId());
    ApiSession manager = signedIn(tenant, Role.MANAGER, location);

    makeCode(manager, location, "Bar", "TILL");
    postCode(manager, elsewhere, "Bar", "TILL").expectStatus().isForbidden();
    postCode(signedIn(tenant, Role.STAFF, location), location, "Bar", "TILL")
        .expectStatus()
        .isForbidden();
    postCode(owner, UUID.randomUUID(), "Bar", "TILL").expectStatus().isNotFound();
    postCode(owner, location, " ", "TILL").expectStatus().isBadRequest();
  }

  @Test
  void makingAndUsingCode_areInTheAuditLog_underWhoMadeIt_withoutTheCode() {
    String ownerId =
        (String)
            owner
                .get("/api/v1/me")
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody()
                .get("id");
    String code = makeCode(owner, location, "Wok line", "KITCHEN");
    pairingIn(typeCode(tenant, code));

    for (String action : new String[] {"DEVICE_PAIRING_CODE_MADE", "DEVICE_PAIRED"}) {
      owner
          .get("/api/v1/audit-events?action=" + action)
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.content.length()")
          .isEqualTo(1)
          .jsonPath("$.content[0].actorId")
          .isEqualTo(ownerId)
          .jsonPath("$.content[0].actorType")
          .isEqualTo("USER");
    }
    assertThat(
            schemaOwner
                .jdbc()
                .sql(
                    """
                    select detail from audit_events
                     where tenant_id = :id and action like 'DEVICE_%'
                    """)
                .param("id", tenant.getId())
                .query(String.class)
                .list())
        .containsExactly("Wok line, KITCHEN", "Wok line, KITCHEN");
  }

  private ApiSession operator(String... roles) {
    ApiSession operator = browser(tenant);
    operator.get("/api/v1/auth/csrf").expectStatus().isNoContent();
    operator.useAccessToken(tokens.issueForOperator(UUID.randomUUID(), List.of(roles)).value());
    return operator;
  }

  private void allows(ApiSession session, int limit, int paired) {
    limited(
        session.get("/api/v1/admin/locations/%s/device-limit".formatted(location)), limit, paired);
  }

  private static void limited(ResponseSpec response, int limit, int paired) {
    response
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.limit")
        .isEqualTo(limit)
        .jsonPath("$.paired")
        .isEqualTo(paired);
  }

  private static void refusedAsFull(ResponseSpec response) {
    refusedWith(response, "DEVICE_LIMIT_REACHED");
  }

  private static void refusedWith(ResponseSpec response, String code) {
    response.expectStatus().isEqualTo(409).expectBody().jsonPath("$.code").isEqualTo(code);
  }

  private static String platformLimitPath(UUID tenantId, UUID location) {
    return "/api/v1/platform/tenants/%s/locations/%s/device-limit".formatted(tenantId, location);
  }

  private void foundBy(String code, Tenant restaurant) {
    lookUp(code)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.tenant")
        .isEqualTo(restaurant.getSlug())
        .jsonPath("$.name")
        .isEqualTo(restaurant.getName());
  }

  /** As a new tablet asks: no restaurant named, no cookie, no CSRF token. */
  private ResponseSpec lookUp(String code) {
    return client
        .post()
        .uri(LOOKUP)
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("code", code))
        .exchange()
        .expectAll(conformsToContract());
  }

  private void setStatus(String status) {
    schemaOwner
        .jdbc()
        .sql("update tenants set status = :status where id = :id")
        .param("status", status)
        .param("id", tenant.getId())
        .update();
  }

  private long codesKept() {
    return schemaOwner
        .jdbc()
        .sql("select count(*) from device_pairing_codes where tenant_id = :id")
        .param("id", tenant.getId())
        .query(Long.class)
        .single();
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
    return pairingIn(postPair(session, location, name, kind));
  }

  private static Pairing pairingIn(ResponseSpec response) {
    Map<?, ?> answer =
        response.expectStatus().isCreated().expectBody(Map.class).returnResult().getResponseBody();
    UUID id = UUID.fromString((String) ((Map<?, ?>) answer.get("device")).get("id"));
    return new Pairing(id, (String) answer.get("credential"));
  }

  private static ResponseSpec postPair(
      ApiSession session, UUID location, String name, String kind) {
    return session.post(devicesPath(location), Map.of("name", name, "kind", kind));
  }

  private static String makeCode(ApiSession session, UUID location, String name, String kind) {
    return (String)
        postCode(session, location, name, kind)
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("code");
  }

  private static ResponseSpec postCode(
      ApiSession session, UUID location, String name, String kind) {
    return session.post(
        "/api/v1/admin/locations/%s/device-pairing-codes".formatted(location),
        Map.of("name", name, "kind", kind));
  }

  private ResponseSpec typeCode(Tenant restaurant, String code) {
    return browser(restaurant).post(PAIRING, Map.of("code", code));
  }

  private static int statusOf(ResponseSpec response) {
    return response.returnResult().getStatus().value();
  }

  private static void refusedCode(ResponseSpec response) {
    response
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_PAIRING_CODE");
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

package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.application.StaffManagement;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestExtras;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/** Employees an owner or a manager adds with a name and a PIN, without an email (KAN-495). */
class EmployeeE2eIT extends ApiE2eTest {

  private static final Pattern TOKEN_PARAM = Pattern.compile("\\?token=([A-Za-z0-9_-]+)");
  private static final String USERS = "/api/v1/admin/users";
  private static final String PIN = "4071";
  private static final String OTHER_PIN = "925813";

  @Autowired private SchemaOwner schemaOwner;
  @Autowired private StaffManagement staff;

  private Tenant tenant;
  private UUID location;
  private UUID elsewhere;
  private ApiSession owner;
  private UUID ownerId;
  private ApiSession manager;
  private UUID managerId;
  private String credential;

  @BeforeEach
  void openRestaurant() {
    tenant = newTenant();
    location = TestLocations.insert(schemaOwner.jdbc(), tenant.getId());
    elsewhere = TestLocations.insert(schemaOwner.jdbc(), tenant.getId());
    TestExtras.turnOn(schemaOwner.jdbc(), location);
    String ownerEmail = newEmail();
    ownerId = saveUser(tenant, ownerEmail, Role.OWNER).getId();
    owner = signedIn(ownerEmail);
    String managerEmail = newEmail();
    managerId = person(managerEmail, Role.MANAGER, location);
    manager = signedIn(managerEmail);
    credential =
        (String)
            body(owner
                    .post(
                        "/api/v1/admin/locations/%s/devices".formatted(location),
                        Map.of("name", "Front counter", "kind", "TILL"))
                    .expectStatus()
                    .isCreated())
                .get("credential");
  }

  @Test
  void employeeAddedByManager_clocksInAndOut_andStaysOnTheTimeSheetOnceRemoved() {
    Map<?, ?> added = body(add(manager, "Ana Lopez", PIN, location).expectStatus().isCreated());
    assertThat(added.get("email")).isNull();
    assertThat(added.get("roles")).isEqualTo(List.of("STAFF"));
    final String id = added.get("id").toString();

    ApiSession ana = onTill(PIN);
    press(ana, "CLOCK_IN").expectStatus().isCreated();
    press(ana, "CLOCK_OUT").expectStatus().isCreated();
    // The till is all they have.
    ana.get(USERS).expectStatus().isForbidden();

    status(manager, id, "DISABLED").expectStatus().isOk();

    enter(PIN).expectStatus().isEqualTo(422);
    ana.get("/api/v1/me/time-clock").expectStatus().isUnauthorized();
    manager
        .get("/api/v1/admin/locations/%s/time-sheet".formatted(location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.people.length()")
        .isEqualTo(1)
        .jsonPath("$.people[0].name")
        .isEqualTo("Ana Lopez");

    status(manager, id, "ACTIVE").expectStatus().isOk();
    onTill(PIN);
  }

  @Test
  void listsShowPeopleWithoutAnEmail() {
    add(owner, "Ana Lopez", PIN, location);
    add(owner, "Ben Okafor", OTHER_PIN, location);

    for (String query : new String[] {"?q=lopez", "?q=LOPEZ&sort=email"}) {
      manager
          .get(USERS + query)
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.content.length()")
          .isEqualTo(1)
          .jsonPath("$.content[0].name")
          .isEqualTo("Ana Lopez")
          .jsonPath("$.content[0].email")
          .doesNotHaveJsonPath();
    }
    owner
        .get("/api/v1/locations/%s/staff".formatted(location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(3);
  }

  @Test
  void manager_addsPeopleToTheirOwnLocationOnly() {
    refused(add(manager, "Ana", PIN, elsewhere), 403, "LOCATION_NOT_ASSIGNED");
    refused(add(owner, "Ana", PIN, UUID.randomUUID()), 404, "NOT_FOUND");

    add(owner, "Ana", PIN, elsewhere).expectStatus().isCreated();
  }

  /** Nothing is left behind of a person whose PIN was refused. */
  @Test
  void takenOrEasyPin_addsNobody() {
    add(manager, "Ana", PIN, location).expectStatus().isCreated();

    for (String pin : new String[] {PIN, "1234"}) {
      refused(add(manager, "Ben Okafor", pin, location), 422, "PIN_NOT_ACCEPTED");
    }

    owner.get(USERS + "?q=okafor").expectBody().jsonPath("$.content.length()").isEqualTo(0);
  }

  @ParameterizedTest
  @ValueSource(strings = {"407", "4071928", "40a1", ""})
  void pin_hasFourToSixDigits(String pin) {
    add(owner, "Ana", pin, location).expectStatus().isBadRequest();
  }

  /** The restaurant's first PINs, all at once. */
  @RepeatedTest(3)
  void firstEmployees_addedAtTheSameMoment_allWork() {
    List<String> pins = List.of(PIN, "5182", "6293", "7304");

    List<CompletableFuture<Integer>> answers =
        pins.stream()
            .map(pin ->
                CompletableFuture.supplyAsync(
                    () -> add(owner, "Employee", pin, location).returnResult().getStatus().value()))
            .toList();

    assertThat(answers.stream().map(CompletableFuture::join)).containsOnly(201);
    pins.forEach(this::onTill);
  }

  @Test
  void changedPin_replacesTheOldOne_andIsAudited() {
    String id = id(add(manager, "Ana", PIN, location));

    changePin(manager, id, OTHER_PIN).expectStatus().isNoContent();

    enter(PIN).expectStatus().isEqualTo(422);
    onTill(OTHER_PIN);
    owner
        .get("/api/v1/audit-events?action=STAFF_PIN_SET")
        .expectBody()
        .jsonPath("$.content[0].actorId")
        .isEqualTo(managerId.toString())
        .jsonPath("$.content[0].targetId")
        .isEqualTo(id);
  }

  @Test
  void manager_changesPinsOfTheirOwnStaffOnly() {
    String both = id(add(owner, "Ana", PIN, location));
    TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), UUID.fromString(both), elsewhere);
    final UUID nowhere = saveUser(tenant, newEmail(), Role.STAFF).getId();
    final UUID otherManager = person(newEmail(), Role.MANAGER, location);
    final UUID guest = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();

    refused(changePin(manager, both, OTHER_PIN), 403, "LOCATION_NOT_ASSIGNED");
    refused(changePin(manager, nowhere, OTHER_PIN), 403, "LOCATION_NOT_ASSIGNED");
    for (UUID person : List.of(ownerId, managerId, otherManager)) {
      refused(changePin(manager, person, OTHER_PIN), 403, "ROLE_CHANGE_NOT_ALLOWED");
    }
    refused(changePin(manager, guest, OTHER_PIN), 404, "NOT_FOUND");
  }

  @Test
  void owner_changesAnyPinButAnOwners() {
    UUID secondOwner = saveUser(tenant, newEmail(), Role.OWNER).getId();
    UUID guest = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();

    changePin(owner, managerId, OTHER_PIN).expectStatus().isNoContent();
    for (UUID person : List.of(ownerId, secondOwner, guest)) {
      refused(changePin(owner, person, PIN), 403, "ROLE_CHANGE_NOT_ALLOWED");
    }
  }

  @Test
  void employeeGivenAnEmail_choosesPassword_andKeepsTheirPin() {
    String id = id(add(manager, "Ana", PIN, location));
    String email = newEmail();
    refused(put(owner, id, "role", Map.of("role", "MANAGER")), 409, "STAFF_EMAIL_NOT_VERIFIED");

    giveEmail(manager, id, email)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.email")
        .isEqualTo(email)
        .jsonPath("$.invitedAt")
        .exists();
    onTill(PIN);

    String mail = Mailbox.text(mailbox().await("You're invited to join the team", email));
    String chosen = TestData.password();
    ApiSession ana = browser(tenant);
    ana.post(
            "/api/v1/auth/password/reset",
            Map.of("token", Mailbox.find(TOKEN_PARAM, mail), "password", chosen))
        .expectStatus()
        .isNoContent();
    ana.signIn(email, chosen);
    ana.get("/api/v1/me").expectStatus().isOk();
    onTill(PIN);
    refused(giveEmail(manager, id, newEmail()), 409, "EMAIL_ALREADY_SET");
    put(owner, id, "role", Map.of("role", "MANAGER")).expectStatus().isOk();
  }

  /** An operator takes the invitation back; the person goes on working, and the link is dead. */
  @Test
  void withdrawnInvitation_keepsTheEmployee_withoutTheEmail() {
    String id = id(add(manager, "Ana", PIN, location));
    String email = newEmail();
    giveEmail(manager, id, email).expectStatus().isOk();
    String mail = Mailbox.text(mailbox().await("You're invited to join the team", email));
    put(owner, id, "role", Map.of("role", "MANAGER")).expectStatus().isOk();

    try (TenantContext.Scope scope = TenantContext.open(tenant.getId())) {
      staff.revokeInvitation(UUID.fromString(id));
    }

    refused(
        browser(tenant)
            .post(
                "/api/v1/auth/password/reset",
                Map.of("token", Mailbox.find(TOKEN_PARAM, mail), "password", TestData.password())),
        422,
        "INVALID_RESET_TOKEN");
    Map<?, ?> kept = body(manager.get(USERS + "/" + id).expectStatus().isOk());
    assertThat(kept.get("email")).isNull();
    assertThat(kept.get("invitedAt")).isNull();
    assertThat(kept.get("roles")).isEqualTo(List.of("STAFF"));
    onTill(PIN);
  }

  @Test
  void emailOfAnotherAccount_isRefused() {
    String taken = newEmail();
    saveUser(tenant, taken, Role.CUSTOMER);

    refused(
        giveEmail(owner, id(add(owner, "Ana", PIN, location)), taken), 409, "USER_ALREADY_EXISTS");
  }

  private UUID person(String email, Role role, UUID worksAt) {
    UUID id = saveUser(tenant, email, role).getId();
    TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), id, worksAt);
    return id;
  }

  private ApiSession signedIn(String email) {
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static ResponseSpec add(ApiSession by, String name, String pin, UUID worksAt) {
    return by.post(USERS, Map.of("name", name, "pin", pin, "locationId", worksAt));
  }

  private static ResponseSpec changePin(ApiSession by, Object id, String pin) {
    return put(by, id, "pin", Map.of("pin", pin));
  }

  private static ResponseSpec giveEmail(ApiSession by, String id, String email) {
    return put(by, id, "email", Map.of("email", email));
  }

  private static ResponseSpec status(ApiSession by, String id, String status) {
    return put(by, id, "status", Map.of("status", status));
  }

  private static ResponseSpec put(ApiSession by, Object id, String what, Map<String, ?> body) {
    return by.send(HttpMethod.PUT, "%s/%s/%s".formatted(USERS, id, what), body, headers -> {});
  }

  private static ResponseSpec press(ApiSession by, String kind) {
    return by.post("/api/v1/me/time-clock/punches", Map.of("id", UUID.randomUUID(), "kind", kind));
  }

  private ResponseSpec enter(String pin) {
    return till().post("/api/v1/device/pin-sign-in", Map.of("pin", pin));
  }

  private ApiSession onTill(String pin) {
    ApiSession session = till();
    session.post("/api/v1/device/pin-sign-in", Map.of("pin", pin)).expectStatus().isOk();
    return session;
  }

  private ApiSession till() {
    ApiSession session = browser(tenant);
    session.post("/api/v1/auth/device", Map.of("credential", credential)).expectStatus().isOk();
    return session;
  }

  private static String id(ResponseSpec added) {
    return body(added.expectStatus().isCreated()).get("id").toString();
  }

  private static Map<?, ?> body(ResponseSpec response) {
    return response.expectBody(Map.class).returnResult().getResponseBody();
  }

  private static void refused(ResponseSpec response, int status, String code) {
    response.expectStatus().isEqualTo(status).expectBody().jsonPath("$.code").isEqualTo(code);
  }
}

package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestExtras;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/** Staff enter a short PIN on a paired till and work there as themselves (KAN-363). */
class StaffPinE2eIT extends ApiE2eTest {

  private static final String MY_PIN = "/api/v1/me/pin";
  private static final String PIN_SIGN_IN = "/api/v1/device/pin-sign-in";
  private static final String APPROVALS = "/api/v1/device/approvals";
  private static final String STAFF_PIN = "4071";
  private static final String MANAGER_PIN = "925813";
  private static final String NOBODYS_PIN = "6802";

  @Autowired private SchemaOwner schemaOwner;

  private Tenant tenant;
  private UUID location;
  private ApiSession owner;
  private UUID tillId;
  private ApiSession till;

  @BeforeEach
  void pairTill() {
    tenant = newTenant();
    location = TestLocations.insert(schemaOwner.jdbc(), tenant.getId());
    TestExtras.turnOn(schemaOwner.jdbc(), location);
    owner = person(Role.OWNER, null).session();
    tillId = pair(location);
    till = signedInTill();
  }

  @Test
  void personOnTill_worksThereAsThemselves_andOpensNothingElse() {
    Person staff = person(Role.STAFF, location);
    choose(staff.session(), STAFF_PIN).expectStatus().isNoContent();

    ApiSession onTill = onTill(STAFF_PIN);

    onTill.get("/api/v1/orders?locationId=" + location).expectStatus().isOk();
    onTill.get("/api/v1/locations/%s/menu".formatted(location)).expectStatus().isOk();
    onTill.get("/api/v1/me").expectStatus().isForbidden();
    choose(onTill, NOBODYS_PIN).expectStatus().isForbidden();
    till.get("/api/v1/device/staff")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.length()")
        .isEqualTo(1)
        .jsonPath("$[0].id")
        .isEqualTo(staff.id().toString())
        .jsonPath("$[0].role")
        .isEqualTo("STAFF");
  }

  @Test
  void audit_namesThePersonAndTheTill() {
    Person staff = person(Role.STAFF, location);
    choose(staff.session(), STAFF_PIN);
    enter(till, STAFF_PIN).expectStatus().isOk();

    owner
        .get("/api/v1/audit-events?action=PIN_SIGN_IN_SUCCEEDED")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].actorType")
        .isEqualTo("USER")
        .jsonPath("$.content[0].actorId")
        .isEqualTo(staff.id().toString())
        .jsonPath("$.content[0].deviceId")
        .isEqualTo(tillId.toString());
  }

  /** An owner's PIN is as short as any other, so it opens the till's location and its list. */
  @Test
  void ownerOnTill_doesNotReachOtherLocationsOrSettings() {
    Person second = person(Role.OWNER, null);
    choose(second.session(), STAFF_PIN).expectStatus().isNoContent();
    UUID elsewhere = TestLocations.insert(schemaOwner.jdbc(), tenant.getId());

    ApiSession onTill = onTill(STAFF_PIN);

    onTill.get("/api/v1/locations/" + location).expectStatus().isOk();
    onTill.get("/api/v1/locations/" + elsewhere).expectStatus().isForbidden();
    onTill.get("/api/v1/admin/locations").expectStatus().isForbidden();
    onTill.get("/api/v1/audit-events").expectStatus().isForbidden();
  }

  @Test
  void fifthWrongPin_locksTheTill_untilManagerUnlocksIt() {
    choose(person(Role.STAFF, location).session(), STAFF_PIN);
    for (String tries : new String[] {"4 tries", "3 tries", "2 tries"}) {
      wrongPin(tries);
    }
    // A right PIN in between doesn't give anyone more guesses.
    enter(signedInTill(), STAFF_PIN).expectStatus().isOk();
    wrongPin("1 try");

    locked(enter(till, NOBODYS_PIN));
    locked(enter(till, STAFF_PIN));
    owner
        .get("/api/v1/admin/locations/%s/devices".formatted(location))
        .expectBody()
        .jsonPath("$.content[0].pinLockedAt")
        .exists();
    unlock(person(Role.STAFF, location).session(), location).expectStatus().isForbidden();
    UUID elsewhere = TestLocations.insert(schemaOwner.jdbc(), tenant.getId());
    unlock(owner, elsewhere).expectStatus().isNotFound();
    unlock(person(Role.MANAGER, location).session(), location).expectStatus().isNoContent();

    enter(till, STAFF_PIN).expectStatus().isOk();
    for (String action : new String[] {"DEVICE_PINS_LOCKED", "DEVICE_PINS_UNLOCKED"}) {
      owner
          .get("/api/v1/audit-events?action=" + action)
          .expectBody()
          .jsonPath("$.content.length()")
          .isEqualTo(1)
          .jsonPath("$.content[0].targetId")
          .isEqualTo(tillId.toString());
    }
  }

  @Test
  void pin_worksOnlyWhereThePersonWorks() {
    UUID elsewhere = TestLocations.insert(schemaOwner.jdbc(), tenant.getId());
    choose(person(Role.STAFF, elsewhere).session(), STAFF_PIN).expectStatus().isNoContent();

    wrongPin(STAFF_PIN, "4 tries");
    till.get("/api/v1/device/staff").expectBody().jsonPath("$.length()").isEqualTo(0);
  }

  /** The answer is the same for both, so it doesn't tell whose PIN is taken. */
  @Test
  void choosingPin_refusesTakenAndEasyOnes_theSameWay() {
    choose(person(Role.STAFF, location).session(), STAFF_PIN).expectStatus().isNoContent();
    Person second = person(Role.STAFF, location);

    for (String pin : new String[] {STAFF_PIN, "1234", "0000"}) {
      choose(second.session(), pin)
          .expectStatus()
          .isEqualTo(422)
          .expectBody()
          .jsonPath("$.code")
          .isEqualTo("PIN_NOT_ACCEPTED")
          .jsonPath("$.detail")
          .isEqualTo("Choose a different PIN.");
    }
    choose(second.session(), MANAGER_PIN).expectStatus().isNoContent();
  }

  /** The restaurant's first PINs, all at once, and each sent twice. */
  @RepeatedTest(5)
  void firstPins_chosenAtTheSameMoment_allWork() {
    List<Person> team = Stream.generate(() -> person(Role.STAFF, location)).limit(6).toList();
    List<String> digits = List.of("4071", "5182", "6293", "7304", "8415", "9526");

    List<CompletableFuture<Integer>> answers =
        IntStream.range(0, 2 * team.size())
            .mapToObj(i ->
                CompletableFuture.supplyAsync(() ->
                    choose(team.get(i % team.size()).session(), digits.get(i % team.size()))
                        .returnResult()
                        .getStatus()
                        .value()))
            .toList();

    assertThat(answers.stream().map(CompletableFuture::join)).containsOnly(204);
    digits.forEach(this::onTill);
  }

  @ParameterizedTest
  @ValueSource(strings = {"407", "4071928", "40a1", ""})
  void choosingPin_takesFourToSixDigits(String pin) {
    choose(owner, pin).expectStatus().isBadRequest();
  }

  @Test
  void newPin_replacesTheOldOne() {
    ApiSession staff = person(Role.STAFF, location).session();
    choose(staff, STAFF_PIN);
    choose(staff, MANAGER_PIN).expectStatus().isNoContent();

    wrongPin(STAFF_PIN, "4 tries");
    enter(till, MANAGER_PIN).expectStatus().isOk();
  }

  @Test
  void unpairingTheTill_signsThePersonOut() {
    choose(person(Role.STAFF, location).session(), STAFF_PIN);
    ApiSession onTill = onTill(STAFF_PIN);

    owner
        .send(
            HttpMethod.DELETE,
            "/api/v1/admin/locations/%s/devices/%s".formatted(location, tillId),
            null,
            headers -> {})
        .expectStatus()
        .isNoContent();

    onTill.get("/api/v1/orders").expectStatus().isUnauthorized();
  }

  @Test
  void disablingThePerson_stopsTheirPinAndToken() {
    Person staff = person(Role.STAFF, location);
    choose(staff.session(), STAFF_PIN);
    ApiSession onTill = onTill(STAFF_PIN);

    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/users/%s/status".formatted(staff.id()),
            Map.of("status", "DISABLED"),
            headers -> {})
        .expectStatus()
        .is2xxSuccessful();

    onTill.get("/api/v1/orders").expectStatus().isUnauthorized();
    wrongPin(STAFF_PIN, "4 tries");
  }

  @Test
  void approval_takesManagersPin() {
    choose(person(Role.STAFF, location).session(), STAFF_PIN);
    Person manager = person(Role.MANAGER, location);
    choose(manager.session(), MANAGER_PIN);
    ApiSession onTill = onTill(STAFF_PIN);

    approve(onTill, STAFF_PIN)
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("APPROVAL_NEEDS_MANAGER");
    approve(onTill, NOBODYS_PIN).expectStatus().isEqualTo(422);
    approve(onTill, MANAGER_PIN)
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.id")
        .exists()
        .jsonPath("$.expiresAt")
        .exists();
    owner
        .get("/api/v1/audit-events?action=ACTION_APPROVED")
        .expectBody()
        .jsonPath("$.content[0].actorId")
        .isEqualTo(manager.id().toString())
        .jsonPath("$.content[0].deviceId")
        .isEqualTo(tillId.toString());
    // Signed in with a password on no till, a manager has no use for one.
    approve(manager.session(), MANAGER_PIN).expectStatus().isForbidden();
  }

  /** The same digits belong to someone else in another restaurant, or to nobody. */
  @Test
  void pinOfOneRestaurant_isUnknownInAnother() {
    choose(person(Role.STAFF, location).session(), STAFF_PIN);
    final UUID here = location;

    pairTill();

    assertThat(location).isNotEqualTo(here);
    wrongPin(STAFF_PIN, "4 tries");
  }

  private void wrongPin(String left) {
    wrongPin(NOBODYS_PIN, left);
  }

  private void wrongPin(String pin, String left) {
    enter(till, pin)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("WRONG_PIN")
        .jsonPath("$.detail")
        .isEqualTo("Wrong PIN. %s left.".formatted(left));
  }

  private static void locked(ResponseSpec response) {
    response
        .expectStatus()
        .isEqualTo(423)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PIN_ENTRY_LOCKED");
  }

  private static ResponseSpec choose(ApiSession session, String pin) {
    return session.send(HttpMethod.PUT, MY_PIN, Map.of("pin", pin), headers -> {});
  }

  private static ResponseSpec enter(ApiSession session, String pin) {
    return session.post(PIN_SIGN_IN, Map.of("pin", pin));
  }

  private static ResponseSpec approve(ApiSession session, String pin) {
    return session.post(APPROVALS, Map.of("action", "CASH_DRAWER", "pin", pin));
  }

  private ResponseSpec unlock(ApiSession session, UUID at) {
    return session.send(
        HttpMethod.DELETE,
        "/api/v1/admin/locations/%s/devices/%s/pin-lock".formatted(at, tillId),
        null,
        headers -> {});
  }

  /** A till's session with the token the person got for their PIN. */
  private ApiSession onTill(String pin) {
    ApiSession session = signedInTill();
    enter(session, pin).expectStatus().isOk();
    return session;
  }

  private String credential;

  private UUID pair(UUID at) {
    Map<?, ?> answer =
        owner
            .post(
                "/api/v1/admin/locations/%s/devices".formatted(at),
                Map.of("name", "Front counter", "kind", "TILL"))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody();
    credential = (String) answer.get("credential");
    return UUID.fromString((String) ((Map<?, ?>) answer.get("device")).get("id"));
  }

  private ApiSession signedInTill() {
    ApiSession session = browser(tenant);
    session.post("/api/v1/auth/device", Map.of("credential", credential)).expectStatus().isOk();
    return session;
  }

  private Person person(Role role, UUID worksAt) {
    String email = newEmail();
    UUID id = saveUser(tenant, email, role).getId();
    if (worksAt != null) {
      TestStaff.assign(schemaOwner.jdbc(), tenant.getId(), id, worksAt);
    }
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return new Person(id, session);
  }

  private record Person(UUID id, ApiSession session) {}
}

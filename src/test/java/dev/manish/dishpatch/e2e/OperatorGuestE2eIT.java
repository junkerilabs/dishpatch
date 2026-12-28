package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * An administrator looks after a restaurant's guest from inside it (KAN-355), over real HTTP:
 * corrects their details, adds points, has a password link sent and, with a reason, deletes the
 * account. Staff accounts and another restaurant's guests stay out of reach.
 */
class OperatorGuestE2eIT extends ApiE2eTest {

  private static final MediaType MERGE_PATCH =
      MediaType.parseMediaType("application/merge-patch+json");

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  private Tenant tenant;
  private String email;
  private UUID guest;
  private ApiSession admin;

  @BeforeEach
  void enterRestaurant() {
    tenant = newTenant();
    email = newEmail();
    guest = saveUser(tenant, email, Role.CUSTOMER).getId();
    admin = inside(tenant);
  }

  @Test
  void administrator_correctsDetails_andTheOwnerReadsWho() {
    rename(admin, guest, "Ana Lima")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.name")
        .isEqualTo("Ana Lima")
        .jsonPath("$.email")
        .isEqualTo(email);
    admin
        .get(path(guest))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.name")
        .isEqualTo("Ana Lima");

    owner()
        .get("/api/v1/audit-events?action=OPERATOR_ACCESS_CHANGED")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].targetId")
        .isEqualTo("PATCH %s".formatted(path(guest)))
        .jsonPath("$.content[0].operatorName")
        .isNotEmpty();
  }

  @Test
  void administrator_cannotChangeTheSignInEmail() {
    change(admin, guest, Map.of("email", newEmail())).expectStatus().isBadRequest();

    assertThat(signsIn()).as("the guest signs in as before").isTrue();
  }

  @Test
  void administrator_sendsThePasswordLink_toTheGuestOnly() {
    admin.post("%s/password-reset".formatted(path(guest)), null).expectStatus().isAccepted();

    mailbox().await("Reset your password", email);
  }

  @Test
  void administrator_addsPoints_butNeverTakesMoreThanThereAre() {
    adjust(50).expectStatus().isOk().expectBody().jsonPath("$.balanceAfter").isEqualTo(50);

    adjust(-51)
        .expectStatus()
        .isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOYALTY_INSUFFICIENT_POINTS");
    adjust(1_000_001).expectStatus().isBadRequest();
    adjust(-50).expectStatus().isOk().expectBody().jsonPath("$.balanceAfter").isEqualTo(0);
  }

  @Test
  void administrator_deletesTheAccount_onlyWithReason() {
    delete(admin, guest, null)
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("OPERATOR_REASON_REQUIRED");
    delete(admin, guest, "Asked%20by%20phone").expectStatus().isNoContent();

    admin.get(path(guest)).expectStatus().isNotFound();
    browser(tenant)
        .post("/api/v1/auth/login", Map.of("email", email, "password", PASSWORD))
        .expectStatus()
        .isUnauthorized();
  }

  @Test
  void staffAndOtherRestaurantsGuests_areNotFound() {
    UUID manager = saveUser(tenant, newEmail(), Role.MANAGER).getId();
    rename(admin, manager, "Ana").expectStatus().isNotFound();
    admin.post("%s/password-reset".formatted(path(manager)), null).expectStatus().isNotFound();
    delete(admin, manager, "Test").expectStatus().isNotFound();

    ApiSession elsewhere = inside(newTenant());
    rename(elsewhere, guest, "Ana").expectStatus().isNotFound();
    delete(elsewhere, guest, "Test").expectStatus().isNotFound();

    ApiSession owner = owner();
    owner.get(path(guest)).expectStatus().isForbidden();
    assertThat(signsIn()).as("the guest's account is as it was").isTrue();
  }

  private boolean signsIn() {
    ApiSession browser = browser(tenant);
    return browser.signIn(email, PASSWORD) != null;
  }

  private ResponseSpec adjust(int points) {
    return admin.post(
        "/api/v1/loyalty/members/%s/adjustments".formatted(guest),
        Map.of("points", points, "reason", "Sorry for the wait"));
  }

  private static ResponseSpec rename(ApiSession operator, UUID user, String name) {
    return change(operator, user, Map.of("name", name));
  }

  private static ResponseSpec change(ApiSession operator, UUID user, Map<String, String> changes) {
    return operator.send(
        HttpMethod.PATCH,
        path(user),
        changes,
        headers -> {
          headers.setContentType(MERGE_PATCH);
          headers.set(HttpHeaders.IF_MATCH, "*");
        });
  }

  private static ResponseSpec delete(ApiSession operator, UUID user, String reason) {
    return operator.send(
        HttpMethod.DELETE,
        path(user),
        null,
        headers -> {
          if (reason != null) {
            headers.set("X-Operator-Reason", reason);
          }
        });
  }

  private ApiSession owner() {
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    return owner;
  }

  private ApiSession inside(Tenant restaurant) {
    String operatorEmail = newEmail();
    operators.saveAndFlush(
        new Operator(
            operatorEmail,
            passwordEncoder.encode(PASSWORD),
            TestData.fullName(),
            OperatorRole.ADMIN));
    ApiSession operator = browser(restaurant);
    operator.signInAsOperator(operatorEmail, PASSWORD);
    operator
        .post(
            "/api/v1/platform/tenants/%s/operator-access".formatted(restaurant.getId()),
            Map.of("reason", "A guest called"))
        .expectStatus()
        .isOk();
    return operator;
  }

  private static String path(UUID user) {
    return "/api/v1/admin/customer-accounts/%s".formatted(user);
  }
}

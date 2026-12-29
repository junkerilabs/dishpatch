package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.api.OperatorSignInController;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * A support operator signs in, works inside one restaurant and leaves it, over real HTTP the way
 * the console does; the restaurant's owner reads about it afterwards (KAN-349).
 */
class OperatorAccessE2eIT extends ApiE2eTest {

  private static final String ACCESS = "/api/v1/operator-access";
  private static final String CATEGORIES = "/api/v1/menu/categories";
  private static final String REASON = "The owner asked us to check the lunch menu";

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @Test
  void operator_looksIntoOneRestaurant_andTheOwnerReadsWhy() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    owner.post(CATEGORIES, Map.of("name", "Lunch")).expectStatus().isCreated();
    String email = newEmail();
    String name = TestData.fullName();
    operators.saveAndFlush(
        new Operator(email, passwordEncoder.encode(PASSWORD), name, OperatorRole.SUPPORT));
    ApiSession operator = browser(tenant);
    final String console = operator.signInAsOperator(email, PASSWORD);

    // The session keeps the token this answers and sends it from now on.
    operator
        .post(
            "/api/v1/platform/tenants/%s/operator-access".formatted(tenant.getId()),
            Map.of("reason", REASON))
        .expectStatus()
        .isOk();
    readsTheMenu(operator);
    operator.post(CATEGORIES, Map.of("name", "Dinner")).expectStatus().isForbidden();
    operator
        .post("%s/step-up".formatted(ACCESS), Map.of("code", operator.nextOperatorCode()))
        .expectStatus()
        .isOk();
    readsTheMenu(operator);

    operator.send(HttpMethod.DELETE, ACCESS, null, headers -> {}).expectStatus().isNoContent();
    operator
        .get(CATEGORIES)
        .expectStatus()
        .isUnauthorized()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("OPERATOR_ACCESS_ENDED");

    owner
        .get("/api/v1/audit-events?action=OPERATOR_ACCESS_STARTED")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].operatorName")
        .isEqualTo(name)
        .jsonPath("$.content[0].note")
        .isEqualTo(REASON);
    signOutEndsTheNextVisit(operator, console, tenant);
  }

  @Test
  void administrator_opensTheAdmin_andWorksThere() {
    Tenant tenant = newTenant();
    String email = newEmail();
    String name = TestData.fullName();
    operators.saveAndFlush(
        new Operator(email, passwordEncoder.encode(PASSWORD), name, OperatorRole.ADMIN));
    ApiSession console = browser(tenant);
    console.signInAsOperator(email, PASSWORD);
    console
        .post(
            "/api/v1/platform/tenants/%s/operator-access".formatted(tenant.getId()),
            Map.of("reason", REASON))
        .expectStatus()
        .isOk();
    Object code =
        console
            .post("%s/handover".formatted(ACCESS), null)
            .expectStatus()
            .isOk()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("code");

    ApiSession admin = browser(tenant);
    admin.post("/api/v1/auth/operator-access", Map.of("code", code)).expectStatus().isOk();
    admin.get(ACCESS).expectStatus().isOk().expectBody().jsonPath("$.operatorName").isEqualTo(name);
    admin.get("/api/v1/admin/branding").expectStatus().isOk();
    admin.get("/api/v1/loyalty/settings").expectStatus().isOk();
    // Nobody works on the staff's accounts or the providers' secrets from here.
    admin.get("/api/v1/admin/users").expectStatus().isForbidden();

    console.send(HttpMethod.DELETE, ACCESS, null, headers -> {}).expectStatus().isNoContent();
    admin.get(ACCESS).expectStatus().isUnauthorized();
  }

  @Test
  void supportOperator_opensTheAdmin_forThePrintersOnly() {
    Tenant tenant = newTenant();
    ApiSession console = inside(tenant, OperatorRole.SUPPORT);
    Object code =
        console
            .post("%s/handover".formatted(ACCESS), null)
            .expectStatus()
            .isOk()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("code");

    ApiSession admin = browser(tenant);
    admin.post("/api/v1/auth/operator-access", Map.of("code", code)).expectStatus().isOk();
    admin.get(ACCESS).expectStatus().isOk().expectBody().jsonPath("$.role").isEqualTo("SUPPORT");
    admin.get("/api/v1/admin/locations").expectStatus().isOk();
    admin
        .get("/api/v1/locations/%s/printers".formatted(UUID.randomUUID()))
        .expectStatus()
        .isNotFound();
    admin.get("/api/v1/admin/branding").expectStatus().isForbidden();
    admin.get("/api/v1/admin/users").expectStatus().isForbidden();
  }

  /** The console's sign-out ends the operator's work inside the restaurant too. */
  private static void signOutEndsTheNextVisit(ApiSession operator, String console, Tenant tenant) {
    operator.useAccessToken(console);
    operator
        .post(
            "/api/v1/platform/tenants/%s/operator-access".formatted(tenant.getId()),
            Map.of("reason", REASON))
        .expectStatus()
        .isOk();
    String inside = operator.accessToken();

    operator.useAccessToken(console);
    operator
        .post("%s/logout".formatted(OperatorSignInController.AUTH_PATH), null)
        .expectStatus()
        .isNoContent();

    operator.useAccessToken(inside);
    operator.get(CATEGORIES).expectStatus().isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  private static void readsTheMenu(ApiSession operator) {
    operator
        .get(CATEGORIES)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].name")
        .isEqualTo("Lunch");
  }
}

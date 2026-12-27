package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.AuthenticatorApp;
import dev.manish.dishpatch.support.PasskeyDevice;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Passkeys over real HTTP with an emulated browser and device (KAN-190): add several, sign in with
 * one, remove one, and every way an answer can be wrong.
 */
class PasskeyE2eIT extends ApiE2eTest {

  private static final String PASSKEYS = "/api/v1/me/passkeys";
  private static final String SIGN_IN = "/api/v1/auth/passkey";

  @Autowired private DataSource dataSource;
  @LocalServerPort private int port;

  @Test
  void severalPasskeys_eachSignsIn_andRemovedOneStops() {
    Tenant tenant = newTenant();
    Person customer = person(tenant, Role.CUSTOMER);
    PasskeyDevice phone = new PasskeyDevice(ALLOWED_ORIGIN);
    PasskeyDevice laptop = new PasskeyDevice(ALLOWED_ORIGIN);

    final String phoneKey = add(customer, phone, "My phone").path("id").asString();
    add(customer, laptop, "Laptop");

    JsonNode listed = body(customer.browser().get(PASSKEYS), 200);
    assertThat(listed.findValuesAsString("label")).containsExactly("My phone", "Laptop");
    assertThat(listed.get(0).path("site").asString()).isEqualTo("shop.e2e.test");
    assertThat(listed.get(0).has("lastUsedAt")).isFalse();

    ApiSession elsewhere = browser(tenant);
    signIn(elsewhere, phone)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.secondFactorSetupRequired")
        .isEqualTo(false);
    assertThat(body(elsewhere.get("/api/v1/me"), 200).path("email").asString())
        .isEqualTo(customer.email());
    assertThat(elsewhere.refreshToken()).isNotBlank();
    assertThat(body(elsewhere.get(PASSKEYS), 200).get(0).has("lastUsedAt")).isTrue();
    signIn(browser(tenant), laptop).expectStatus().isOk();

    remove(customer.browser(), phoneKey).expectStatus().isNoContent();
    refuse(remove(customer.browser(), phoneKey), 404, "NOT_FOUND");
    refuse(signIn(browser(tenant), phone), 422, "PASSKEY_REFUSED");
    signIn(browser(tenant), laptop).expectStatus().isOk();
    // The password keeps working beside them.
    browser(tenant).signIn(customer.email(), PASSWORD);
    assertThat(actions(tenant)).contains("PASSKEY_ADDED", "PASSKEY_REMOVED");
  }

  @Test
  void addingOne_needsPasswordConfirmedEmailAndTheRightWebsite() {
    Tenant tenant = newTenant();
    Person customer = person(tenant, Role.CUSTOMER);

    refuse(
        start(customer.browser(), WRONG_PASSWORD, ALLOWED_ORIGIN),
        422,
        "CURRENT_PASSWORD_INCORRECT");
    // The API's own address: a site it answers, but not one with passkeys.
    String apiSite = "http://localhost:%d".formatted(port);
    refuse(start(customer.browser(), PASSWORD, apiSite), 503, "PASSKEYS_NOT_AVAILABLE");
    refuse(start(customer.browser(), PASSWORD, null), 503, "PASSKEYS_NOT_AVAILABLE");
    JdbcClient.create(dataSource)
        .sql("update users set email_verified_at = null where id = ?")
        .param(customer.id())
        .update();
    refuse(start(customer.browser(), PASSWORD, ALLOWED_ORIGIN), 403, "EMAIL_NOT_VERIFIED");
  }

  @Test
  void anAttempt_worksOnce_forItsOwnPersonAndPurposeOnly() {
    Tenant tenant = newTenant();
    Person customer = person(tenant, Role.CUSTOMER);
    Person other = person(tenant, Role.CUSTOMER);
    PasskeyDevice phone = new PasskeyDevice(ALLOWED_ORIGIN);

    JsonNode started = body(start(customer.browser(), PASSWORD, ALLOWED_ORIGIN), 200);
    Map<String, Object> answer = phone.create(started.path("publicKey").toString());
    refuse(finish(other.browser(), started, answer), 422, "PASSKEY_REFUSED");
    // Someone else's try used the attempt up.
    refuse(finish(customer.browser(), started, answer), 422, "PASSKEY_REFUSED");

    add(customer, phone, "Phone");
    ApiSession browser = browser(tenant);
    JsonNode signingIn = body(startSignIn(browser), 200);
    Map<String, Object> signed = phone.get(signingIn.path("publicKey").toString());
    finishSignIn(browser, signingIn, signed).expectStatus().isOk();
    refuse(finishSignIn(browser(tenant), signingIn, signed), 422, "PASSKEY_REFUSED");
    // The signature belongs to the first challenge, not to a new attempt.
    refuse(
        finishSignIn(browser(tenant), body(startSignIn(browser(tenant)), 200), signed),
        422,
        "PASSKEY_REFUSED");
  }

  @Test
  void anotherWebsite_cannotUseItsVisitorsPasskey() {
    Tenant tenant = newTenant();
    Person customer = person(tenant, Role.CUSTOMER);
    PasskeyDevice phone = new PasskeyDevice(ALLOWED_ORIGIN);
    add(customer, phone, "Phone");

    phone.visit("https://elsewhere.e2e.test");

    refuse(signIn(browser(tenant), phone), 422, "PASSKEY_REFUSED");
  }

  @Test
  void anotherRestaurantOnTheSameWebsite_doesNotKnowThePasskey() {
    Tenant tenant = newTenant();
    Person customer = person(tenant, Role.CUSTOMER);
    PasskeyDevice phone = new PasskeyDevice(ALLOWED_ORIGIN);
    String passkey = add(customer, phone, "Phone").path("id").asString();
    Tenant otherTenant = newTenant();
    Person stranger = person(otherTenant, Role.CUSTOMER);

    refuse(signIn(browser(otherTenant), phone), 422, "PASSKEY_REFUSED");
    refuse(remove(stranger.browser(), passkey), 404, "NOT_FOUND");
    signIn(browser(tenant), phone).expectStatus().isOk();
  }

  @Test
  void copiedDevice_isRefusedOnceItsCounterFallsBehind() {
    Tenant tenant = newTenant();
    Person customer = person(tenant, Role.CUSTOMER);
    PasskeyDevice key = new PasskeyDevice(ALLOWED_ORIGIN);
    add(customer, key, "Security key");
    JdbcClient.create(dataSource)
        .sql("update user_passkeys set signature_count = 1000 where user_id = ?")
        .param(customer.id())
        .update();

    refuse(signIn(browser(tenant), key), 422, "PASSKEY_REFUSED");
  }

  @Test
  void passkey_countsAsBothSteps_andWorksWhilePasswordsAreLocked_butNotWhenDisabled() {
    Tenant tenant = newTenant();
    Person manager = person(tenant, Role.MANAGER);
    PasskeyDevice phone = new PasskeyDevice(ALLOWED_ORIGIN);
    add(manager, phone, "Phone");
    turnOnAuthenticator(manager.browser());
    for (int attempt = 0; attempt < 5; attempt++) {
      browser(tenant)
          .post("/api/v1/auth/login", Map.of("email", manager.email(), "password", WRONG_PASSWORD))
          .expectStatus()
          .isUnauthorized();
    }

    ApiSession browser = browser(tenant);
    signIn(browser, phone).expectStatus().isOk();
    browser.get("/api/v1/admin/users").expectStatus().isOk();

    JdbcClient.create(dataSource)
        .sql("update users set status = 'DISABLED' where id = ?")
        .param(manager.id())
        .update();
    refuse(signIn(browser(tenant), phone), 422, "PASSKEY_REFUSED");
  }

  @Test
  void personWithAnAuthenticator_needsItsCodeToAddOne() {
    Person manager = person(newTenant(), Role.MANAGER);
    AuthenticatorApp app = turnOnAuthenticator(manager.browser());

    refuse(start(manager.browser(), PASSWORD, ALLOWED_ORIGIN), 403, "SECOND_FACTOR_REQUIRED");
    refuse(startWithCode(manager.browser(), "000000x"), 422, "INVALID_SECOND_FACTOR_CODE");
    startWithCode(manager.browser(), app.nextCode()).expectStatus().isOk();
  }

  @Test
  void deletedAccount_leavesNoPasskeyBehind() {
    Tenant tenant = newTenant();
    Person customer = person(tenant, Role.CUSTOMER);
    PasskeyDevice phone = new PasskeyDevice(ALLOWED_ORIGIN);
    add(customer, phone, "Phone");

    customer
        .browser()
        .post("/api/v1/me/deletion", Map.of("currentPassword", PASSWORD))
        .expectStatus()
        .isNoContent();

    refuse(signIn(browser(tenant), phone), 422, "PASSKEY_REFUSED");
    assertThat(
            JdbcClient.create(dataSource)
                .sql("select count(*) from user_passkeys where user_id = ?")
                .param(customer.id())
                .query(Long.class)
                .single())
        .isZero();
  }

  @Test
  void elevenPasskeys_areTooMany() {
    Tenant tenant = newTenant();
    Person customer = person(tenant, Role.CUSTOMER);
    for (int i = 0; i < 10; i++) {
      add(customer, new PasskeyDevice(ALLOWED_ORIGIN), "Device %d".formatted(i));
    }

    refuse(start(customer.browser(), PASSWORD, ALLOWED_ORIGIN), 422, "PASSKEY_LIMIT_REACHED");
  }

  private record Person(UUID id, String email, ApiSession browser) {}

  private Person person(Tenant tenant, Role role) {
    String email = newEmail();
    UUID id = saveUser(tenant, email, role).getId();
    ApiSession browser = browser(tenant);
    browser.signIn(email, PASSWORD);
    return new Person(id, email, browser);
  }

  private static JsonNode add(Person person, PasskeyDevice device, String label) {
    JsonNode started = body(start(person.browser(), PASSWORD, ALLOWED_ORIGIN), 200);
    Map<String, Object> answer =
        attempt(started, device.create(started.path("publicKey").toString()));
    answer.put("label", label);
    return body(person.browser().post(PASSKEYS, answer), 201);
  }

  private static ResponseSpec start(ApiSession browser, String password, String origin) {
    return browser.send(
        HttpMethod.POST,
        PASSKEYS + "/options",
        Map.of("currentPassword", password),
        headers -> headers.setOrigin(origin));
  }

  private static ResponseSpec startWithCode(ApiSession browser, String code) {
    return browser.send(
        HttpMethod.POST,
        PASSKEYS + "/options",
        Map.of("currentPassword", PASSWORD, "code", code),
        headers -> headers.setOrigin(ALLOWED_ORIGIN));
  }

  private static ResponseSpec finish(
      ApiSession browser, JsonNode started, Map<String, Object> credential) {
    Map<String, Object> answer = attempt(started, credential);
    answer.put("label", "Phone");
    return browser.post(PASSKEYS, answer);
  }

  private static ResponseSpec signIn(ApiSession browser, PasskeyDevice device) {
    JsonNode started = body(startSignIn(browser), 200);
    return finishSignIn(browser, started, device.get(started.path("publicKey").toString()));
  }

  private static ResponseSpec startSignIn(ApiSession browser) {
    return browser.send(
        HttpMethod.POST, SIGN_IN + "/options", null, headers -> headers.setOrigin(ALLOWED_ORIGIN));
  }

  private static ResponseSpec finishSignIn(
      ApiSession browser, JsonNode started, Map<String, Object> credential) {
    return browser.post(SIGN_IN, attempt(started, credential));
  }

  private static Map<String, Object> attempt(JsonNode started, Map<String, Object> credential) {
    return new HashMap<>(
        Map.of("attemptId", started.path("attemptId").asString(), "credential", credential));
  }

  private static ResponseSpec remove(ApiSession browser, String passkey) {
    return browser.send(
        HttpMethod.DELETE, "%s/%s".formatted(PASSKEYS, passkey), null, headers -> {});
  }

  private static AuthenticatorApp turnOnAuthenticator(ApiSession browser) {
    JsonNode setUp =
        body(browser.post("/api/v1/me/authenticator", Map.of("currentPassword", PASSWORD)), 200);
    AuthenticatorApp app = new AuthenticatorApp(setUp.path("secret").asString());
    browser
        .post("/api/v1/me/authenticator/confirmation", Map.of("code", app.nextCode()))
        .expectStatus()
        .isOk();
    return app;
  }

  private static JsonNode body(ResponseSpec response, int status) {
    return JsonMapper.shared()
        .readTree(
            response
                .expectStatus()
                .isEqualTo(status)
                .expectBody()
                .returnResult()
                .getResponseBody());
  }

  private static void refuse(ResponseSpec response, int status, String code) {
    response.expectStatus().isEqualTo(status).expectBody().jsonPath("$.code").isEqualTo(code);
  }

  private List<String> actions(Tenant tenant) {
    return JdbcClient.create(dataSource)
        .sql("select action from audit_events where tenant_id = ?")
        .param(tenant.getId())
        .query(String.class)
        .list();
  }
}

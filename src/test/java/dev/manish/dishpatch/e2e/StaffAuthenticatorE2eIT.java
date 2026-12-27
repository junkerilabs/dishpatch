package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.AuthenticatorApp;
import dev.manish.dishpatch.support.TestData;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Restaurant staff protect their sign-in with an authenticator app over real HTTP (KAN-182): set it
 * up, sign in with it, get back in without it, and an owner requiring it from everyone.
 */
class StaffAuthenticatorE2eIT extends ApiE2eTest {

  private static final String LOGIN = "/api/v1/auth/login";
  private static final String AUTHENTICATOR = "/api/v1/me/authenticator";
  private static final String RULES = "/api/v1/admin/sign-in-settings";
  private static final String USERS = "/api/v1/admin/users";

  @Autowired private DataSource dataSource;
  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @Test
  void enrolledOwner_signsInOnlyWithCode_andEachCodeWorksOnce() {
    Tenant tenant = newTenant();
    Person owner = person(tenant, Role.OWNER);
    ApiSession other = browser(tenant);
    other.signIn(owner.email(), PASSWORD);

    turnOn(owner);

    // The change ended the session on the other device and kept this one.
    other.get("/api/v1/me").expectStatus().isUnauthorized();
    owner.browser().get(USERS).expectStatus().isOk();

    ApiSession browser = browser(tenant);
    refuse(login(browser, owner, null), 403, "SECOND_FACTOR_REQUIRED");
    refuse(login(browser, owner, " "), 403, "SECOND_FACTOR_REQUIRED");
    refuse(login(browser, owner, "not-a-code"), 422, "INVALID_SECOND_FACTOR_CODE");
    String code = owner.app().nextCode();
    login(browser, owner, code)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.secondFactorSetupRequired")
        .isEqualTo(false);
    browser.get(USERS).expectStatus().isOk();
    refuse(login(browser(tenant), owner, code), 422, "INVALID_SECOND_FACTOR_CODE");
    // A wrong password says nothing about the second step.
    refuse(
        browser(tenant).post(LOGIN, Map.of("email", owner.email(), "password", WRONG_PASSWORD)),
        401,
        "INVALID_CREDENTIALS");
  }

  @Test
  void wrongCodes_lockTheAccountLikeWrongPasswords() {
    Tenant tenant = newTenant();
    Person owner = person(tenant, Role.OWNER);
    turnOn(owner);

    // A right password in between must not clear the count.
    for (int attempt = 0; attempt < 5; attempt++) {
      refuse(login(browser(tenant), owner, "WRONG"), 422, "INVALID_SECOND_FACTOR_CODE");
      if (attempt < 4) {
        refuse(login(browser(tenant), owner, null), 403, "SECOND_FACTOR_REQUIRED");
      }
    }

    refuse(login(browser(tenant), owner, owner.app().nextCode()), 401, "INVALID_CREDENTIALS");
    assertThat(actions(tenant)).contains("ACCOUNT_LOCKED");
  }

  @Test
  void recoveryCode_signsInOnce_isAudited_andCanBeReplaced() {
    Tenant tenant = newTenant();
    Person manager = person(tenant, Role.MANAGER);
    List<String> codes = turnOn(manager);

    assertThat(codes).hasSize(10).doesNotHaveDuplicates();
    assertThat(storedRecoveryCodes(manager)).hasSize(10).allMatch(hash -> hash.startsWith("{"));

    String lost = codes.getFirst().toLowerCase(Locale.ROOT).replace("-", "");
    ApiSession browser = browser(tenant);
    login(browser, manager, lost).expectStatus().isOk();
    refuse(login(browser(tenant), manager, lost), 422, "INVALID_SECOND_FACTOR_CODE");
    browser
        .get(AUTHENTICATOR)
        .expectBody()
        .jsonPath("$.enabled")
        .isEqualTo(true)
        .jsonPath("$.recoveryCodesLeft")
        .isEqualTo(9);

    JsonNode replaced =
        body(browser.post(AUTHENTICATOR + "/recovery-codes", code(manager.app().nextCode())));
    assertThat(replaced.path("recoveryCodes")).hasSize(10);
    refuse(login(browser(tenant), manager, codes.get(1)), 422, "INVALID_SECOND_FACTOR_CODE");
    login(browser(tenant), manager, replaced.path("recoveryCodes").get(0).asString())
        .expectStatus()
        .isOk();
    assertThat(actions(tenant))
        .contains(
            "SECOND_FACTOR_TURNED_ON",
            "SECOND_FACTOR_RECOVERY_CODE_USED",
            "SECOND_FACTOR_RECOVERY_CODES_REPLACED");
  }

  @Test
  void setUp_needsThePasswordAndTheRightCode_andCanBeTurnedOff() {
    Tenant tenant = newTenant();
    Person staff = person(tenant, Role.STAFF);
    ApiSession browser = staff.browser();

    refuse(
        browser.post(AUTHENTICATOR, Map.of("currentPassword", WRONG_PASSWORD)),
        422,
        "CURRENT_PASSWORD_INCORRECT");
    refuse(
        browser.post(AUTHENTICATOR + "/confirmation", code("123456")),
        409,
        "SECOND_FACTOR_NOT_SET_UP");
    String first = startSetUp(staff);
    AuthenticatorApp app = new AuthenticatorApp(startSetUp(staff));
    refuse(
        browser.post(AUTHENTICATOR + "/confirmation", code(new AuthenticatorApp(first).nextCode())),
        422,
        "INVALID_SECOND_FACTOR_CODE");
    // Started but not confirmed: sign-in is unchanged.
    login(browser(tenant), staff, null).expectStatus().isOk();
    browser.post(AUTHENTICATOR + "/confirmation", code(app.nextCode())).expectStatus().isOk();
    refuse(
        browser.post(AUTHENTICATOR, Map.of("currentPassword", PASSWORD)),
        409,
        "SECOND_FACTOR_ALREADY_SET_UP");

    browser.post(AUTHENTICATOR + "/removal", code(app.nextCode())).expectStatus().isNoContent();

    login(browser(tenant), staff, null).expectStatus().isOk();
    assertThat(actions(tenant)).contains("SECOND_FACTOR_TURNED_OFF");
  }

  @Test
  void ownerRequiringIt_leavesStaffOnlyTheirAccountUntilTheySetItUp() {
    Tenant tenant = newTenant();
    Person owner = person(tenant, Role.OWNER);
    final Person manager = person(tenant, Role.MANAGER);
    final Person customer = person(tenant, Role.CUSTOMER);
    Tenant otherTenant = newTenant();
    final Person elsewhere = person(otherTenant, Role.MANAGER);

    refuse(require(owner, true), 409, "SECOND_FACTOR_NOT_SET_UP");
    turnOn(owner);
    require(owner, true)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.secondFactorRequired")
        .isEqualTo(true);

    // Someone already signed in keeps their session; the renewed token has no rights.
    manager
        .browser()
        .post("/api/v1/auth/refresh", null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.secondFactorSetupRequired")
        .isEqualTo(true);
    manager.browser().get(USERS).expectStatus().isForbidden();
    ApiSession browser = browser(tenant);
    login(browser, manager, null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.secondFactorSetupRequired")
        .isEqualTo(true);
    browser.get(USERS).expectStatus().isForbidden();
    browser.get("/api/v1/me").expectStatus().isOk();
    browser.get(AUTHENTICATOR).expectBody().jsonPath("$.required").isEqualTo(true);

    Person settingUp = new Person(manager.id(), manager.email(), browser, manager.apps());
    turnOn(settingUp);
    browser.get(USERS).expectStatus().isOk();
    refuse(
        browser.post(AUTHENTICATOR + "/removal", code(settingUp.app().nextCode())),
        409,
        "SECOND_FACTOR_REQUIRED_BY_RESTAURANT");

    // Customers, and other restaurants, are not asked.
    login(browser(tenant), customer, null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.secondFactorSetupRequired")
        .isEqualTo(false);
    login(browser(otherTenant), elsewhere, null).expectStatus().isOk();
    elsewhere.browser().get(USERS).expectStatus().isOk();
    require(owner, false).expectStatus().isOk();
    assertThat(actions(tenant))
        .contains("STAFF_SECOND_FACTOR_REQUIRED", "STAFF_SECOND_FACTOR_MADE_OPTIONAL");
  }

  @Test
  void reset_byAnOwnerOrOperator_endsSessionsAndIsAudited() {
    Tenant tenant = newTenant();
    Person owner = person(tenant, Role.OWNER);
    Person manager = person(tenant, Role.MANAGER);
    turnOn(owner);
    turnOn(manager);

    refuse(reset(manager.browser(), owner.id()), 403, "ROLE_CHANGE_NOT_ALLOWED");
    refuse(reset(owner.browser(), owner.id()), 403, "ROLE_CHANGE_NOT_ALLOWED");
    reset(owner.browser(), manager.id()).expectStatus().isNoContent();
    refuse(reset(owner.browser(), manager.id()), 409, "SECOND_FACTOR_NOT_SET_UP");
    manager.browser().get("/api/v1/me").expectStatus().isUnauthorized();
    login(browser(tenant), manager, null).expectStatus().isOk();

    // The only owner lost their phone: a platform administrator helps.
    ApiSession operator = operator(tenant);
    operator
        .send(
            HttpMethod.DELETE,
            "/api/v1/platform/tenants/%s/members/%s/authenticator"
                .formatted(tenant.getId(), owner.id()),
            null,
            headers -> {})
        .expectStatus()
        .isNoContent();
    login(browser(tenant), owner, null).expectStatus().isOk();
    assertThat(actions(tenant).stream().filter("SECOND_FACTOR_RESET"::equals)).hasSize(2);
  }

  @Test
  void anotherRestaurantsOwner_findsNobodyToReset() {
    Tenant tenant = newTenant();
    Person manager = person(tenant, Role.MANAGER);
    turnOn(manager);
    Person stranger = person(newTenant(), Role.OWNER);

    refuse(reset(stranger.browser(), manager.id()), 404, "NOT_FOUND");

    refuse(login(browser(tenant), manager, null), 403, "SECOND_FACTOR_REQUIRED");
  }

  /**
   * Someone with a browser of their own.
   *
   * @param apps holds their authenticator app under their id once they set it up
   */
  private record Person(
      UUID id, String email, ApiSession browser, Map<UUID, AuthenticatorApp> apps) {

    AuthenticatorApp app() {
      return apps.get(id);
    }
  }

  private Person person(Tenant tenant, Role role) {
    String email = newEmail();
    UUID id = saveUser(tenant, email, role).getId();
    ApiSession browser = browser(tenant);
    browser.signIn(email, PASSWORD);
    return new Person(id, email, browser, new HashMap<>());
  }

  private static String startSetUp(Person person) {
    JsonNode started =
        body(person.browser().post(AUTHENTICATOR, Map.of("currentPassword", PASSWORD)));
    assertThat(started.path("qrCode").asString()).startsWith("data:image/png;base64,");
    return started.path("secret").asString();
  }

  /** Sets an app up in the person's browser and returns their recovery codes. */
  private static List<String> turnOn(Person person) {
    person.apps().put(person.id(), new AuthenticatorApp(startSetUp(person)));
    JsonNode confirmed =
        body(person.browser().post(AUTHENTICATOR + "/confirmation", code(person.app().nextCode())));
    return confirmed.path("recoveryCodes").valueStream().map(JsonNode::asString).toList();
  }

  private static ResponseSpec login(ApiSession browser, Person person, String code) {
    Map<String, Object> credentials =
        new HashMap<>(Map.of("email", person.email(), "password", PASSWORD));
    if (code != null) {
      credentials.put("code", code);
    }
    return browser.post(LOGIN, credentials);
  }

  private static ResponseSpec require(Person owner, boolean required) {
    return owner
        .browser()
        .send(HttpMethod.PUT, RULES, Map.of("secondFactorRequired", required), headers -> {});
  }

  private static ResponseSpec reset(ApiSession browser, UUID userId) {
    return browser.send(
        HttpMethod.DELETE, "%s/%s/authenticator".formatted(USERS, userId), null, headers -> {});
  }

  private static Map<String, String> code(String code) {
    return Map.of("code", code);
  }

  private static JsonNode body(ResponseSpec response) {
    return JsonMapper.shared()
        .readTree(response.expectStatus().isOk().expectBody().returnResult().getResponseBody());
  }

  private static void refuse(ResponseSpec response, int status, String code) {
    response.expectStatus().isEqualTo(status).expectBody().jsonPath("$.code").isEqualTo(code);
  }

  private ApiSession operator(Tenant tenant) {
    String email = newEmail();
    operators.saveAndFlush(
        new Operator(
            email, passwordEncoder.encode(PASSWORD), TestData.fullName(), OperatorRole.ADMIN));
    ApiSession operator = browser(tenant);
    operator.signInAsOperator(email, PASSWORD);
    return operator;
  }

  private List<String> actions(Tenant tenant) {
    return JdbcClient.create(dataSource)
        .sql("select action from audit_events where tenant_id = ?")
        .param(tenant.getId())
        .query(String.class)
        .list();
  }

  private List<String> storedRecoveryCodes(Person person) {
    return JdbcClient.create(dataSource)
        .sql("select code_hash from user_recovery_codes where user_id = ?")
        .param(person.id())
        .query(String.class)
        .list();
  }
}

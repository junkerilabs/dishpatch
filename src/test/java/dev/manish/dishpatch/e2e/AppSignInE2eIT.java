package dev.manish.dishpatch.e2e;

import static dev.manish.dishpatch.support.OpenApiContract.conformsToContract;
import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.api.SignInController;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantDomain;
import dev.manish.dishpatch.platform.infrastructure.TenantDomainRepository;
import dev.manish.dishpatch.support.AuthenticatorApp;
import dev.manish.dishpatch.support.PasskeyDevice;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * An app on a person's phone signs them in and keeps them signed in over real HTTP, with no cookie
 * and no CSRF token (KAN-364), and finds the restaurant to name.
 */
class AppSignInE2eIT extends ApiE2eTest {

  private static final String APP = "/api/v1/auth/app";
  private static final String BROWSER_REFRESH = "/api/v1/auth/refresh";
  private static final String PASSKEYS = "/api/v1/me/passkeys";
  private static final String LOOKUP = "/api/v1/restaurant-lookup?address={address}";

  @Autowired private DataSource dataSource;
  @Autowired private TenantDomainRepository domains;

  private Tenant tenant;
  private String email;
  private UUID userId;

  @BeforeEach
  void manager() {
    tenant = newTenant();
    email = newEmail();
    userId = saveUser(tenant, email, Role.MANAGER).getId();
  }

  @Test
  void password_signsIn_andTheAppStaysSignedInWithoutCookies() {
    ResponseSpec answer = app("/login", Map.of("email", email, "password", PASSWORD));
    answer
        .expectStatus()
        .isOk()
        .expectCookie()
        .doesNotExist(SignInController.REFRESH_COOKIE)
        .expectHeader()
        .valueEquals(HttpHeaders.CACHE_CONTROL, "no-store");
    JsonNode session = json(answer);
    assertThat(session.path("secondFactorSetupRequired").asBoolean()).isFalse();
    me(session).expectStatus().isOk().expectBody().jsonPath("$.email").isEqualTo(email);

    JsonNode next = body(refresh(session), 200);

    assertThat(next.path("refreshToken").asString())
        .isNotEqualTo(session.path("refreshToken").asString());
    me(next).expectStatus().isOk();
    body(refresh(next), 200);
    Instant familyEnds =
        JdbcClient.create(dataSource)
            .sql("select max(family_expires_at) from refresh_tokens where user_id = ?")
            .param(userId)
            .query(OffsetDateTime.class)
            .single()
            .toInstant();
    assertThat(familyEnds)
        .isBetween(
            Instant.now().plus(Duration.ofDays(90)).minusSeconds(300),
            Instant.now().plus(Duration.ofDays(90)));
  }

  @Test
  void authenticator_isAskedFor_andItsCodeSignsIn() {
    ApiSession browser = browser(tenant);
    browser.signIn(email, PASSWORD);
    JsonNode setUp =
        body(browser.post("/api/v1/me/authenticator", Map.of("currentPassword", PASSWORD)), 200);
    AuthenticatorApp codes = new AuthenticatorApp(setUp.path("secret").asString());
    browser
        .post("/api/v1/me/authenticator/confirmation", Map.of("code", codes.nextCode()))
        .expectStatus()
        .isOk();

    refuse(
        app("/login", Map.of("email", email, "password", PASSWORD)), 403, "SECOND_FACTOR_REQUIRED");
    refuse(
        app("/login", Map.of("email", email, "password", PASSWORD, "code", "000000x")),
        422,
        "INVALID_SECOND_FACTOR_CODE");
    me(body(
            app("/login", Map.of("email", email, "password", PASSWORD, "code", codes.nextCode())),
            200))
        .expectStatus()
        .isOk();
  }

  /** An iPhone app answers with the website's origin, an Android app with its own. */
  @ParameterizedTest
  @ValueSource(strings = {ALLOWED_ORIGIN, ANDROID_APP})
  void passkey_signsIn(String answeringAs) {
    PasskeyDevice phone = phoneWithPasskey();
    JsonNode started = body(app("/passkey/options", Map.of("website", ALLOWED_ORIGIN)), 200);
    Map<String, Object> credential = phone.get(started.path("publicKey").toString(), answeringAs);

    JsonNode session = body(app("/passkey", attempt(started, credential)), 200);

    me(session).expectStatus().isOk().expectBody().jsonPath("$.email").isEqualTo(email);
    body(refresh(session), 200);
    refuse(app("/passkey", attempt(started, credential)), 422, "PASSKEY_REFUSED");
  }

  @Test
  void passkey_isRefused_fromAnUnknownApp_andForAnUnknownWebsite() {
    PasskeyDevice phone = phoneWithPasskey();
    JsonNode started = body(app("/passkey/options", Map.of("website", ALLOWED_ORIGIN)), 200);
    Map<String, Object> credential =
        phone.get(
            started.path("publicKey").toString(),
            "android:apk-key-hash:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");

    refuse(app("/passkey", attempt(started, credential)), 422, "PASSKEY_REFUSED");
    refuse(
        app("/passkey/options", Map.of("website", "https://elsewhere.e2e.test")),
        503,
        "PASSKEYS_NOT_AVAILABLE");
  }

  /** Our Android app's name counts only where apps sign in. */
  @Test
  void androidAnswer_isRefusedAtTheWebsitesSignIn() {
    PasskeyDevice phone = phoneWithPasskey();
    ApiSession browser = browser(tenant);
    JsonNode started =
        body(
            browser.send(
                HttpMethod.POST,
                "/api/v1/auth/passkey/options",
                null,
                headers -> headers.setOrigin(ALLOWED_ORIGIN)),
            200);

    refuse(
        browser.post(
            "/api/v1/auth/passkey",
            attempt(started, phone.get(started.path("publicKey").toString(), ANDROID_APP))),
        422,
        "PASSKEY_REFUSED");
  }

  @Test
  void reusedRefreshToken_endsTheSession() {
    JsonNode first = signedIn();
    JsonNode second = body(refresh(first), 200);
    JdbcClient.create(dataSource)
        .sql("update refresh_tokens set used_at = used_at - interval '1 minute' where user_id = ?")
        .param(userId)
        .update();

    refuse(refresh(first), 401, "INVALID_REFRESH_TOKEN");

    refuse(refresh(second), 401, "INVALID_REFRESH_TOKEN");
  }

  @Test
  void signingOut_endsOnlyThisApp_andSigningOutEverywhereEndsThemAll() {
    JsonNode phone = signedIn();
    final JsonNode tablet = signedIn();

    app("/logout", token(phone)).expectStatus().isNoContent();
    refuse(refresh(phone), 401, "INVALID_REFRESH_TOKEN");
    // Signing out again, or with something that never was a token, changes nothing.
    app("/logout", token(phone)).expectStatus().isNoContent();
    app("/logout", Map.of("refreshToken", "unknown")).expectStatus().isNoContent();
    JsonNode tabletNow = body(refresh(tablet), 200);

    client
        .post()
        .uri("/api/v1/auth/logout-all")
        .header("X-Tenant", tenant.getSlug())
        .headers(headers -> headers.setBearerAuth(tabletNow.path("accessToken").asString()))
        .exchange()
        .expectStatus()
        .isNoContent();

    refuse(refresh(tabletNow), 401, "INVALID_REFRESH_TOKEN");
    refuse(me(tabletNow), 401, "ACCESS_TOKEN_OUTDATED");
  }

  @ParameterizedTest
  @CsvSource({"status,DISABLED", "role,STAFF"})
  void ownersChange_endsTheAppsSessionEarly(String what, String value) {
    final JsonNode session = signedIn();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);

    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/users/%s/%s".formatted(userId, what),
            Map.of(what, value),
            headers -> {})
        .expectStatus()
        .is2xxSuccessful();

    refuse(refresh(session), 401, "INVALID_REFRESH_TOKEN");
    refuse(me(session), 401, "ACCESS_TOKEN_OUTDATED");
  }

  /** So a script on the website can't trade the hidden cookie's session for one it can read. */
  @Test
  void oneKindOfToken_isNoGoodInTheOthersPlace() {
    JsonNode appSession = signedIn();
    ApiSession browser = browser(tenant);
    browser.signIn(email, PASSWORD);

    refuse(
        app("/refresh", Map.of("refreshToken", browser.refreshToken())),
        401,
        "INVALID_REFRESH_TOKEN");
    refuse(
        client
            .post()
            .uri(BROWSER_REFRESH)
            .header("X-Tenant", tenant.getSlug())
            .cookie(ApiSession.CSRF_COOKIE, "csrf")
            .header(ApiSession.CSRF_HEADER, "csrf")
            .cookie(SignInController.REFRESH_COOKIE, appSession.path("refreshToken").asString())
            .exchange()
            .expectAll(conformsToContract()),
        401,
        "INVALID_REFRESH_TOKEN");

    // Neither try ended the session it came from.
    body(refresh(appSession), 200);
    browser.post(BROWSER_REFRESH, null).expectStatus().isOk();
  }

  @ParameterizedTest
  @CsvSource({"Origin,https://shop.e2e.test", "Sec-Fetch-Site,same-origin"})
  void browsers_areRefusedAtEveryCall(String header, String value) {
    Map<String, Object> login = Map.of("email", email, "password", PASSWORD);
    Map<String, Object> passkey =
        Map.of("attemptId", UUID.randomUUID().toString(), "credential", Map.of("id", "x"));

    refuse(app("/login", login, header, value), 403, "APPS_ONLY");
    refuse(
        app("/passkey/options", Map.of("website", ALLOWED_ORIGIN), header, value),
        403,
        "APPS_ONLY");
    refuse(app("/passkey", passkey, header, value), 403, "APPS_ONLY");
    refuse(app("/refresh", Map.of("refreshToken", "x"), header, value), 403, "APPS_ONLY");
    refuse(app("/logout", Map.of("refreshToken", "x"), header, value), 403, "APPS_ONLY");
  }

  @Test
  void anotherRestaurant_doesNotKnowTheAppsToken() {
    JsonNode session = signedIn();
    Tenant other = newTenant();

    refuse(post(other, APP + "/refresh", token(session)), 401, "INVALID_REFRESH_TOKEN");
    post(other, APP + "/logout", token(session)).expectStatus().isNoContent();

    body(refresh(session), 200);
  }

  @Test
  void lookup_findsRestaurant_byShortNameOrWebsite() {
    String host = "order-%s.example.com".formatted(tenant.getId());
    TenantDomain domain = new TenantDomain(tenant, host);
    domain.markVerified(Instant.now());
    domains.save(domain);

    for (String address :
        new String[] {
          tenant.getSlug(),
          "  %s ".formatted(tenant.getSlug().toUpperCase(Locale.ROOT)),
          host,
          "https://%s/menu?table=4".formatted(host),
          "%s/menu".formatted(host)
        }) {
      lookUp(address)
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.tenant")
          .isEqualTo(tenant.getSlug())
          .jsonPath("$.name")
          .isEqualTo(tenant.getName());
    }
  }

  @Test
  void lookup_hidesWhatIsNotOpen() {
    String host = "new-%s.example.com".formatted(tenant.getId());
    domains.save(new TenantDomain(tenant, host));

    refuse(lookUp(host), 404, "TENANT_NOT_FOUND");
    refuse(lookUp("no such place"), 404, "TENANT_NOT_FOUND");
    refuse(lookUp("http://["), 404, "TENANT_NOT_FOUND");
    lookUp(" ").expectStatus().isBadRequest();
    lookUp("a\u0000").expectStatus().isBadRequest();
    setStatus("SUSPENDED");
    refuse(lookUp(tenant.getSlug()), 403, "TENANT_SUSPENDED");
    setStatus("ARCHIVED");
    refuse(lookUp(tenant.getSlug()), 404, "TENANT_NOT_FOUND");
  }

  private void setStatus(String status) {
    JdbcClient.create(dataSource)
        .sql("update tenants set status = ? where id = ?")
        .params(status, tenant.getId())
        .update();
  }

  private ResponseSpec lookUp(String address) {
    return client.get().uri(LOOKUP, address).exchange().expectAll(conformsToContract());
  }

  private PasskeyDevice phoneWithPasskey() {
    PasskeyDevice phone = new PasskeyDevice(ALLOWED_ORIGIN);
    ApiSession browser = browser(tenant);
    browser.signIn(email, PASSWORD);
    JsonNode started =
        body(
            browser.send(
                HttpMethod.POST,
                PASSKEYS + "/options",
                Map.of("currentPassword", PASSWORD),
                headers -> headers.setOrigin(ALLOWED_ORIGIN)),
            200);
    Map<String, Object> answer =
        attempt(started, phone.create(started.path("publicKey").toString()));
    answer.put("label", "Phone");
    browser.post(PASSKEYS, answer).expectStatus().isCreated();
    return phone;
  }

  private JsonNode signedIn() {
    return body(app("/login", Map.of("email", email, "password", PASSWORD)), 200);
  }

  private ResponseSpec refresh(JsonNode session) {
    return app("/refresh", token(session));
  }

  private static Map<String, Object> token(JsonNode session) {
    return Map.of("refreshToken", session.path("refreshToken").asString());
  }

  private ResponseSpec me(JsonNode session) {
    return client
        .get()
        .uri("/api/v1/me")
        .header("X-Tenant", tenant.getSlug())
        .headers(headers -> headers.setBearerAuth(session.path("accessToken").asString()))
        .exchange()
        .expectAll(conformsToContract());
  }

  private ResponseSpec app(String path, Map<String, Object> body) {
    return post(tenant, APP + path, body);
  }

  private ResponseSpec app(String path, Map<String, Object> body, String header, String value) {
    return request(tenant, APP + path)
        .header(header, value)
        .body(body)
        .exchange()
        .expectAll(conformsToContract());
  }

  private ResponseSpec post(Tenant restaurant, String uri, Map<String, Object> body) {
    return request(restaurant, uri).body(body).exchange().expectAll(conformsToContract());
  }

  private RestTestClient.RequestBodySpec request(Tenant restaurant, String uri) {
    return client
        .post()
        .uri(uri)
        .header("X-Tenant", restaurant.getSlug())
        .contentType(MediaType.APPLICATION_JSON);
  }

  private static Map<String, Object> attempt(JsonNode started, Map<String, Object> credential) {
    return new HashMap<>(
        Map.of("attemptId", started.path("attemptId").asString(), "credential", credential));
  }

  private static JsonNode body(ResponseSpec response, int status) {
    return json(response.expectStatus().isEqualTo(status));
  }

  private static JsonNode json(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }

  private static void refuse(ResponseSpec response, int status, String code) {
    response.expectStatus().isEqualTo(status).expectBody().jsonPath("$.code").isEqualTo(code);
  }
}

package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestLocations;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * An operator turns a restaurant's paid extras on and off (KAN-412): the till and the kitchen
 * screen at a location, and the restaurant's own app (KAN-427).
 */
class ExtraE2eIT extends ApiE2eTest {

  private static final String OFFERS = "/api/v1/platform/extras";

  @Autowired private SchemaOwner schemaOwner;
  @Autowired private AccessTokenIssuer tokens;

  private Tenant tenant;
  private UUID location;
  private ApiSession owner;
  private ApiSession operator;
  private String operatorToken;

  @BeforeEach
  void openRestaurant() {
    tenant = newTenant();
    location = TestLocations.insert(schemaOwner.jdbc(), tenant.getId());
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    operator = browser(tenant);
    operatorToken =
        tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR", "OPERATOR_BILLING")).value();
  }

  @Test
  void device_isPairedOnlyWhereItsExtraIsOn_andPairedOnesKeepWorking() {
    refused(pair("TILL"), "EXTRA_NOT_ON");
    refused(makeCode("KITCHEN"), "EXTRA_NOT_ON");

    set(locationExtra("TILL"), Map.of("status", "ACTIVE")).expectStatus().isOk();
    final String credential =
        (String)
            pair("TILL")
                .expectStatus()
                .isCreated()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody()
                .get("credential");
    refused(pair("KITCHEN"), "EXTRA_NOT_ON");

    // An overdue payment only warns.
    set(locationExtra("TILL"), Map.of("status", "PAST_DUE")).expectStatus().isOk();
    final String code =
        (String)
            makeCode("TILL")
                .expectStatus()
                .isCreated()
                .expectBody(Map.class)
                .returnResult()
                .getResponseBody()
                .get("code");

    set(locationExtra("TILL"), Map.of("status", "PAUSED")).expectStatus().isOk();
    refused(pair("TILL"), "EXTRA_NOT_ON");
    refused(
        browser(tenant).post("/api/v1/auth/device/pairing", Map.of("code", code)), "EXTRA_NOT_ON");
    browser(tenant)
        .post("/api/v1/auth/device", Map.of("credential", credential))
        .expectStatus()
        .isOk();

    // The code was not used up by the refusal.
    set(locationExtra("TILL"), Map.of("status", "ACTIVE")).expectStatus().isOk();
    browser(tenant)
        .post("/api/v1/auth/device/pairing", Map.of("code", code))
        .expectStatus()
        .isCreated();
  }

  @Test
  void app_answersOnOrOffWithNoSignIn_andStopsAtTheEndOfThePaidMonth() {
    assertAppIs(false);
    // Whoever never had an app is not refused for it: something else sent the order.
    placeFromAnApp().expectBody().jsonPath("$.code").isEqualTo("VALIDATION_FAILED");

    set(restaurantExtra(), Map.of("status", "ACTIVE")).expectStatus().isOk();
    assertAppIs(true);

    Map<?, ?> canceled = body(set(restaurantExtra(), Map.of("status", "CANCELED")));
    assertThat(Instant.parse((String) canceled.get("paidThrough")))
        .isAfter(Instant.now().plus(Duration.ofDays(27)));
    assertThat(canceled.get("on")).isEqualTo(true);
    assertAppIs(true);

    set(restaurantExtra(), Map.of("status", "CANCELED", "paidThrough", Instant.now().toString()))
        .expectStatus()
        .isOk();
    assertAppIs(false);
    refused(placeFromAnApp(), "APP_SWITCHED_OFF");
    // The website's own order is only checked as any other.
    browser(tenant)
        .post(ordersPath(), Map.of())
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("VALIDATION_FAILED");

    set(restaurantExtra(), Map.of("status", "ACTIVE")).expectStatus().isOk();
    assertAppIs(true);
  }

  @Test
  void newPrice_isForRestaurantsThatAddTheExtraLater_andTheSetupFeeIsRecordedOnce() {
    set(restaurantExtra(), Map.of("status", "ACTIVE")).expectStatus().isOk();
    Map<?, ?> before = body(asOperator(HttpMethod.GET, OFFERS + "/CUSTOMER_APP", null));
    try {
      changeOffer("59.00", "20.00").expectStatus().isOk();

      set(restaurantExtra(), Map.of("status", "PAUSED")).expectStatus().isOk();
      Map<?, ?> again = body(set(restaurantExtra(), Map.of("status", "ACTIVE")));
      assertThat(again.get("monthlyPrice")).isEqualTo(before.get("monthlyPrice"));
      assertThat(again.get("setupFee")).isEqualTo(before.get("setupFee"));

      Map<?, ?> own =
          body(set(restaurantExtra(), Map.of("status", "ACTIVE", "monthlyPrice", "99.00")));
      assertThat(own.get("monthlyPrice")).isEqualTo("99.00");
      assertThat((List<?>) own.get("history")).hasSize(4);

      Tenant later = newTenant();
      Map<?, ?> theirs =
          body(
              set(
                  "/api/v1/platform/tenants/%s/extras/CUSTOMER_APP".formatted(later.getId()),
                  Map.of("status", "ACTIVE")));
      assertThat(theirs.get("monthlyPrice")).isEqualTo("59.00");
      assertThat(theirs.get("setupFee")).isEqualTo("20.00");
    } finally {
      changeOffer((String) before.get("monthlyPrice"), (String) before.get("setupFee"))
          .expectStatus()
          .isOk();
    }
  }

  @Test
  void owner_seesWhatTheyHaveAndPay_andWhoChangedItInTheAuditLog() {
    set(restaurantExtra(), Map.of("status", "PAST_DUE", "note", "Card declined"))
        .expectStatus()
        .isOk();
    set(locationExtra("TILL"), Map.of("status", "TRIALING")).expectStatus().isOk();

    owner
        .get("/api/v1/admin/extras")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(2)
        .jsonPath("$.content[0].extra")
        .isEqualTo("CUSTOMER_APP")
        .jsonPath("$.content[0].on")
        .isEqualTo(true)
        .jsonPath("$.content[0].warning")
        .value(String.class, warning -> assertThat(warning).contains("overdue"))
        .jsonPath("$.content[0].note")
        .doesNotExist()
        .jsonPath("$.content[1].extra")
        .isEqualTo("TILL")
        .jsonPath("$.content[1].locationId")
        .isEqualTo(location.toString());
    owner
        .get("/api/v1/audit-events?action=EXTRA_CHANGED")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(2)
        .jsonPath("$.content[0].actorType")
        .isEqualTo("OPERATOR");
    inside(tenant, OperatorRole.ADMIN).get("/api/v1/admin/extras").expectStatus().isOk();
  }

  @Test
  void operator_seesWhatCouldBeTurnedOn_andIsRefusedWhatDoesNotFit() {
    asOperator(
            HttpMethod.GET,
            "/api/v1/platform/tenants/%s/locations/%s/extras".formatted(tenant.getId(), location),
            null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.length()")
        .isEqualTo(2)
        .jsonPath("$[0].on")
        .isEqualTo(false)
        .jsonPath("$[0].state")
        .isEqualTo("NONE");
    asOperator(HttpMethod.GET, "/api/v1/platform/tenants/%s/extras".formatted(tenant.getId()), null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.length()")
        .isEqualTo(1)
        .jsonPath("$[0].offer.currency")
        .isEqualTo("USD");
    asOperator(HttpMethod.GET, OFFERS, null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.length()")
        .isEqualTo(3);

    refusedAsInvalid(set(restaurantExtra(), Map.of("status", "PAUSED")));
    refusedAsInvalid(set(restaurantExtra().replace("CUSTOMER_APP", "TILL"), ACTIVE));
    refusedAsInvalid(set(locationExtra("CUSTOMER_APP"), ACTIVE));
    set(locationExtra("TILL").replace(location.toString(), UUID.randomUUID().toString()), ACTIVE)
        .expectStatus()
        .isNotFound();
    set(restaurantExtra().replace(tenant.getId().toString(), UUID.randomUUID().toString()), ACTIVE)
        .expectStatus()
        .isNotFound();
    asOperator(
            HttpMethod.PUT,
            OFFERS + "/TILL",
            Map.of("monthlyPrice", "10.00", "setupFee", "0", "currency", "KWD", "trialDays", 0),
            "\"0\"")
        .expectStatus()
        .isBadRequest();
  }

  @Test
  void supportOperator_isRefusedEveryChange_beforeWhatTheySentIsRead() {
    operatorToken = tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR")).value();

    for (String path : List.of(OFFERS + "/TILL", restaurantExtra(), locationExtra("TILL"))) {
      set(path, Map.of())
          .expectStatus()
          .isForbidden()
          .expectBody()
          .jsonPath("$.code")
          .isEqualTo("ACCESS_DENIED");
    }
  }

  private static final Map<String, String> ACTIVE = Map.of("status", "ACTIVE");

  private void assertAppIs(boolean on) {
    browser(tenant)
        .get("/api/v1/client-config")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.features.customerApp")
        .isEqualTo(on);
  }

  /** An app names no page and keeps no cookie. */
  private ResponseSpec placeFromAnApp() {
    return client
        .post()
        .uri(ordersPath())
        .header("X-Tenant", tenant.getSlug())
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of())
        .exchange();
  }

  private String ordersPath() {
    return "/api/v1/locations/%s/orders".formatted(location);
  }

  private ResponseSpec pair(String kind) {
    return owner.post(
        "/api/v1/admin/locations/%s/devices".formatted(location),
        Map.of("name", "Front counter", "kind", kind));
  }

  private ResponseSpec makeCode(String kind) {
    return owner.post(
        "/api/v1/admin/locations/%s/device-pairing-codes".formatted(location),
        Map.of("name", "Front counter", "kind", kind));
  }

  private String locationExtra(String extra) {
    return "/api/v1/platform/tenants/%s/locations/%s/extras/%s"
        .formatted(tenant.getId(), location, extra);
  }

  private String restaurantExtra() {
    return "/api/v1/platform/tenants/%s/extras/CUSTOMER_APP".formatted(tenant.getId());
  }

  private ResponseSpec changeOffer(String monthlyPrice, String setupFee) {
    String version =
        asOperator(HttpMethod.GET, OFFERS + "/CUSTOMER_APP", null)
            .returnResult()
            .getResponseHeaders()
            .getETag();
    return asOperator(
        HttpMethod.PUT,
        OFFERS + "/CUSTOMER_APP",
        Map.of(
            "monthlyPrice", monthlyPrice, "setupFee", setupFee, "currency", "USD", "trialDays", 0),
        version);
  }

  private ResponseSpec set(String path, Object body) {
    return asOperator(HttpMethod.PUT, path, body);
  }

  private ResponseSpec asOperator(HttpMethod method, String path, Object body) {
    return asOperator(method, path, body, null);
  }

  private ResponseSpec asOperator(HttpMethod method, String path, Object body, String version) {
    return operator.send(
        method,
        path,
        body,
        headers -> {
          headers.setBearerAuth(operatorToken);
          if (version != null) {
            headers.set(HttpHeaders.IF_MATCH, version);
          }
        });
  }

  private static Map<?, ?> body(ResponseSpec response) {
    return response.expectStatus().isOk().expectBody(Map.class).returnResult().getResponseBody();
  }

  private static void refused(ResponseSpec response, String code) {
    response.expectStatus().isEqualTo(409).expectBody().jsonPath("$.code").isEqualTo(code);
  }

  private static void refusedAsInvalid(ResponseSpec response) {
    response
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("INVALID_EXTRA");
  }
}

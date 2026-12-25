package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Catering inquiries over real HTTP (KAN-300): a manager turns them on, a guest sends one, both
 * sides get an email, and staff follow it up. The rate limit is lowered so it can be reached.
 */
@TestPropertySource(
    properties = {
      "dishpatch.rate-limit.policies[0].name=catering-inquiry",
      "dishpatch.rate-limit.policies[0].method=POST",
      "dishpatch.rate-limit.policies[0].path=/api/v1/locations/*/catering-inquiries",
      "dishpatch.rate-limit.policies[0].capacity=6",
      "dishpatch.rate-limit.policies[0].period=1h"
    })
class CateringInquiryE2eIT extends ApiE2eTest {

  private static final LocalDate DATE = LocalDate.now(ZoneId.of("America/Chicago")).plusDays(60);

  @Autowired private DataSource dataSource;

  /** One test, because the rate limit counts every request from this address. */
  @Test
  void inquiry_goesFromTheGuest_toTheStaff_andNoFurther() {
    Tenant tenant = newTenant();
    UUID location = TestLocations.insert(jdbc(), tenant.getId());
    String inbox = newEmail().toLowerCase(Locale.ROOT);
    jdbc()
        .sql("update locations set email = :email where id = :id")
        .param("email", inbox)
        .param("id", location)
        .update();
    ApiSession guest = browser(tenant);
    String email = newEmail();

    // 1: off until the location turns them on.
    assertThat(code(send(guest, location, inquiry(email)).expectStatus().isEqualTo(422)))
        .isEqualTo("CATERING_INQUIRIES_OFF");
    turnOn(signedIn(tenant, location, Role.MANAGER), location);
    guest
        .get("/api/v1/locations/%s".formatted(location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.cateringInquiries")
        .isEqualTo(true);

    // 2 and 3: refused as invalid, and accepted.
    Map<String, Object> incomplete = inquiry(email);
    incomplete.remove("phone");
    assertThat(code(send(guest, location, incomplete).expectStatus().isBadRequest()))
        .isEqualTo("VALIDATION_FAILED");
    String id =
        body(send(guest, location, inquiry(email)).expectStatus().isCreated()).get("id").asString();

    assertThat(Mailbox.text(mailbox().await("Downtown received your catering request", email)))
        .contains("120 guests")
        .contains("12:00 PM")
        .contains("Nothing is booked yet")
        .doesNotContain("Ana")
        .doesNotContain("taco bar");
    assertThat(Mailbox.text(mailbox().await("New catering request at Downtown", inbox)))
        .contains("A taco bar, please.")
        .contains("+12175550123")
        .contains(email.toLowerCase(Locale.ROOT));

    followUp(signedIn(tenant, location, Role.STAFF), location, id);
    othersSeeNothing(tenant, location, id);

    // 4: another restaurant's guests cannot reach this location. 5 and 6 use the limit up.
    send(browser(newTenant()), location, inquiry(email)).expectStatus().isNotFound();
    send(guest, location, incomplete).expectStatus().isBadRequest();
    send(guest, location, incomplete).expectStatus().isBadRequest();
    assertThat(
            code(
                send(guest, location, inquiry(email))
                    .expectStatus()
                    .isEqualTo(429)
                    .expectHeader()
                    .exists(HttpHeaders.RETRY_AFTER)))
        .isEqualTo("RATE_LIMITED");
  }

  private void followUp(ApiSession staff, UUID location, String id) {
    String path = path(location);
    String inquiry = "%s/%s".formatted(path, id);
    JsonNode listed =
        body(
            staff
                .get("%s?status=NEW".formatted(path))
                .expectStatus()
                .isOk()
                .expectHeader()
                .cacheControl(CacheControl.noStore()));
    assertThat(listed.get("content").size()).isEqualTo(1);
    JsonNode first = listed.get("content").get(0);
    assertThat(first.get("id").asString()).isEqualTo(id);
    assertThat(first.get("time").asString()).isEqualTo("%sT12:00:00".formatted(DATE));
    assertThat(first.get("handover").asString()).isEqualTo("DELIVERY");
    assertThat(first.get("message").asString()).isEqualTo("A taco bar, please.");

    String version =
        staff
            .get(inquiry)
            .expectStatus()
            .isOk()
            .expectBody()
            .returnResult()
            .getResponseHeaders()
            .getETag();
    mark(staff, inquiry, version, "CONTACTED")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("CONTACTED");
    mark(staff, inquiry, version, "WON").expectStatus().isEqualTo(412);
    assertThat(body(staff.get("%s?status=NEW".formatted(path))).get("content").size()).isZero();
    assertThat(body(staff.get(path)).get("content").size()).isEqualTo(1);
    assertThat(
            jdbc()
                .sql(
                    """
                    select action from audit_events
                    where target_type = 'catering_inquiry' and target_id = :id
                    """)
                .param("id", id)
                .query(String.class)
                .list())
        .isEqualTo(List.of("CATERING_INQUIRY_CONTACTED"));
  }

  private void othersSeeNothing(Tenant tenant, UUID location, String id) {
    UUID next = TestLocations.insert(jdbc(), tenant.getId());
    signedIn(tenant, next, Role.STAFF).get(path(location)).expectStatus().isForbidden();
    Tenant other = newTenant();
    ApiSession stranger = signedIn(other, TestLocations.insert(jdbc(), other.getId()), Role.OWNER);
    stranger.get("%s/%s".formatted(path(location), id)).expectStatus().isNotFound();
    stranger.get(path(location)).expectStatus().isNotFound();
    browser(tenant).get(path(location)).expectStatus().isUnauthorized();
  }

  private void turnOn(ApiSession manager, UUID location) {
    String path = "/api/v1/admin/locations/%s".formatted(location);
    var read = manager.get(path).expectStatus().isOk().expectBody().returnResult();
    JsonNode stored = JsonMapper.shared().readTree(read.getResponseBody());
    assertThat(stored.get("cateringInquiries").asBoolean()).isFalse();
    Map<String, Object> details = new HashMap<>(CheckoutE2eIT.LOCATION_DETAILS);
    for (String kept : List.of("name", "email", "timeZone", "taxRate", "restaurantFee")) {
      details.put(kept, stored.get(kept).asString());
    }
    details.put("cateringInquiries", true);
    manager
        .send(
            HttpMethod.PUT,
            path,
            details,
            headers -> headers.set(HttpHeaders.IF_MATCH, read.getResponseHeaders().getETag()))
        .expectStatus()
        .isOk();
  }

  private ApiSession signedIn(Tenant tenant, UUID location, Role role) {
    String email = newEmail();
    TestStaff.assign(jdbc(), tenant.getId(), saveUser(tenant, email, role).getId(), location);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static ResponseSpec send(ApiSession session, UUID location, Object inquiry) {
    return session.post(path(location), inquiry);
  }

  private static ResponseSpec mark(
      ApiSession staff, String inquiry, String version, String status) {
    return staff.send(
        HttpMethod.PATCH,
        "%s/status".formatted(inquiry),
        Map.of("status", status),
        headers -> headers.set(HttpHeaders.IF_MATCH, version));
  }

  private static Map<String, Object> inquiry(String email) {
    return new HashMap<>(
        Map.of(
            "name", "Ana",
            "email", email,
            "phone", "+12175550123",
            "time", "%sT12:00:00".formatted(DATE),
            "guests", 120,
            "handover", "DELIVERY",
            "message", "A taco bar, please."));
  }

  private static String path(UUID location) {
    return "/api/v1/locations/%s/catering-inquiries".formatted(location);
  }

  private static String code(ResponseSpec response) {
    return body(response).get("code").asString();
  }

  private static JsonNode body(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }

  private JdbcClient jdbc() {
    return JdbcClient.create(dataSource);
  }
}

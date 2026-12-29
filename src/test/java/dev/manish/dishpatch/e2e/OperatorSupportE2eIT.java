package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.BodyContentSpec;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.json.JsonMapper;

/**
 * Operators help a restaurant with its website and loyalty program (KAN-407), its printers
 * (KAN-408), and its guest files and payouts (KAN-409), from inside it and over real HTTP.
 */
class OperatorSupportE2eIT extends ApiE2eTest {

  private static final String LOYALTY = "/api/v1/loyalty";
  private static final String SITE_DESIGN = "/api/v1/admin/site-design";
  private static final String CUSTOMER_EXPORT = "/api/v1/admin/customers/export";
  private static final String REASON = "Asked by phone";
  private static final String REASON_HEADER = "X-Operator-Reason";

  @Autowired private DataSource dataSource;

  private Tenant tenant;
  private UUID location;
  private ApiSession owner;

  @BeforeEach
  void openRestaurant() {
    tenant = newTenant();
    location = TestLocations.insert(JdbcClient.create(dataSource), tenant.getId());
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    owner = browser(tenant);
    owner.signIn(email, PASSWORD);
  }

  @Test
  void administrator_publishesTheWebsite_andTheOwnerSeesDishpatchDidIt() {
    ApiSession admin = inside(tenant, OperatorRole.ADMIN);
    Map<String, Object> content =
        Map.of("top", Map.of("heading", "Fresh momos"), "sections", List.of());

    change(admin, HttpMethod.PUT, "%s/draft".formatted(SITE_DESIGN), content, 0)
        .expectStatus()
        .isOk();
    change(admin, HttpMethod.POST, "%s/publish".formatted(SITE_DESIGN), null, 1)
        .expectStatus()
        .isOk();

    browser(tenant)
        .get("/api/v1/site-design")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.top.heading")
        .isEqualTo("Fresh momos");
    owner
        .get(SITE_DESIGN)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.lastChange.byOperator")
        .isEqualTo(true);
  }

  @Test
  void administrator_runsTheLoyaltyProgram_andArchivesOnlyWithReason() {
    ApiSession admin = inside(tenant, OperatorRole.ADMIN);
    Map<String, Object> campaign =
        Map.of(
            "name",
            TestData.title(),
            "type",
            "MULTIPLIER",
            "multiplier",
            "2.00",
            "menuItemIds",
            List.of(),
            "locationIds",
            List.of(),
            "daysOfWeek",
            List.of(),
            "active",
            true);
    String path =
        "%s/campaigns/%s".formatted(LOYALTY, created(admin, LOYALTY + "/campaigns", campaign));
    owner.get(path).expectStatus().isOk();

    archive(admin, path, null)
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("OPERATOR_REASON_REQUIRED");
    archive(admin, path, REASON).expectStatus().isNoContent();
  }

  @Test
  void administrator_setsMembersTier_andSeesWholeEmailsOnlyByOpeningThem() {
    String email = newEmail();
    UUID guest = saveUser(tenant, email, Role.CUSTOMER).getId();
    ApiSession admin = inside(tenant, OperatorRole.ADMIN);
    admin
        .post(
            "%s/members/%s/adjustments".formatted(LOYALTY, guest),
            Map.of("points", 10, "reason", "Welcome"))
        .expectStatus()
        .isOk();
    String tier =
        created(
            admin,
            "%s/tiers".formatted(LOYALTY),
            Map.of(
                "name",
                TestData.title(),
                "minPoints",
                100,
                "earnMultiplier",
                "1.25",
                "active",
                true));

    String member = "%s/members/%s".formatted(LOYALTY, guest);
    admin
        .send(
            HttpMethod.PUT,
            "%s/tier-override".formatted(member),
            Map.of("tierId", tier),
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isOk();
    admin
        .get("%s/members".formatted(LOYALTY))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.members[0].email")
        .isEqualTo("%c***%s".formatted(email.charAt(0), email.substring(email.indexOf('@'))));
    admin.get(member).expectStatus().isOk().expectBody().jsonPath("$.email").isEqualTo(email);

    viewed()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].targetId")
        .isEqualTo("GET %s".formatted(member));
  }

  @Test
  void supportOperator_addsPrinter_andRemovesItOnlyWithReason() {
    ApiSession admin = inside(tenant, OperatorRole.SUPPORT);
    String printers = "/api/v1/locations/%s/printers".formatted(location);
    String printer =
        "%s/%s"
            .formatted(
                printers,
                created(
                    admin,
                    printers,
                    Map.of(
                        "cpuId",
                        "E2E%s".formatted(TestData.hex(9)),
                        "name",
                        "Kitchen",
                        "role",
                        "KITCHEN")));
    owner.get(printer).expectStatus().isOk();

    remove(admin, printer, null).expectStatus().isBadRequest();
    remove(admin, printer, REASON).expectStatus().isNoContent();
    owner.get(printer).expectStatus().isNotFound();
  }

  @Test
  void administrator_exportsGuestsOnlyWithReason_andTheOwnerReadsIt() {
    ApiSession admin = inside(tenant, OperatorRole.ADMIN);

    admin
        .get(CUSTOMER_EXPORT)
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("OPERATOR_REASON_REQUIRED");
    byte[] file =
        export(admin)
            .expectStatus()
            .isOk()
            .expectHeader()
            .contentTypeCompatibleWith("text/csv")
            .expectBody()
            .returnResult()
            .getResponseBody();
    assertThat(file).isNotNull();
    assertThat(new String(file, StandardCharsets.UTF_8)).contains("Email");
    export(inside(tenant, OperatorRole.BILLING)).expectStatus().isForbidden();

    viewed()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].targetId")
        .isEqualTo("GET %s".formatted(CUSTOMER_EXPORT))
        .jsonPath("$.content[0].note")
        .isEqualTo(REASON);
  }

  @Test
  void operators_seeThePaymentAccount_andOnlyAnAdministratorMaySetItUp_withReason() {
    String payments = "/api/v1/admin/locations/%s/payments".formatted(location);
    ApiSession support = inside(tenant, OperatorRole.SUPPORT);
    support
        .get("%s/account".formatted(payments))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.state")
        .isEqualTo("NOT_STARTED");
    support.get("%s/payouts".formatted(payments)).expectStatus().isForbidden();
    support.post("%s/onboarding".formatted(payments), null).expectStatus().isForbidden();

    // Let in, and told that this location has no account yet.
    inside(tenant, OperatorRole.BILLING)
        .get("%s/payouts".formatted(payments))
        .expectStatus()
        .isEqualTo(422);

    ApiSession admin = inside(tenant, OperatorRole.ADMIN);
    admin
        .post("%s/onboarding".formatted(payments), null)
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("OPERATOR_REASON_REQUIRED");
    admin.post("%s/connect-existing".formatted(payments), null).expectStatus().isForbidden();
  }

  /** The owner's log of the guests' details that operators opened or exported. */
  private BodyContentSpec viewed() {
    return owner
        .get("/api/v1/audit-events?action=OPERATOR_ACCESS_VIEWED")
        .expectStatus()
        .isOk()
        .expectBody();
  }

  private static String created(ApiSession session, String path, Map<String, Object> body) {
    byte[] answer =
        session
            .post(path, body)
            .expectStatus()
            .isCreated()
            .expectBody()
            .returnResult()
            .getResponseBody();
    assertThat(answer).isNotNull();
    return JsonMapper.shared().readTree(answer).get("id").asString();
  }

  private static ResponseSpec change(
      ApiSession session, HttpMethod method, String path, Object body, long version) {
    return session.send(
        method, path, body, headers -> headers.setIfMatch("\"%d\"".formatted(version)));
  }

  private static ResponseSpec archive(ApiSession session, String path, String reason) {
    return session.send(
        HttpMethod.DELETE,
        path,
        null,
        headers -> {
          headers.set(HttpHeaders.IF_MATCH, "*");
          giveReason(headers, reason);
        });
  }

  private static ResponseSpec remove(ApiSession session, String path, String reason) {
    return session.send(HttpMethod.DELETE, path, null, headers -> giveReason(headers, reason));
  }

  private static ResponseSpec export(ApiSession session) {
    return session.send(
        HttpMethod.GET, CUSTOMER_EXPORT, null, headers -> giveReason(headers, REASON));
  }

  private static void giveReason(HttpHeaders headers, String reason) {
    if (reason != null) {
      headers.set(REASON_HEADER, reason.replace(" ", "%20"));
    }
  }
}

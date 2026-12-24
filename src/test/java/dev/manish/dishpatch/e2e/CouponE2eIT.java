package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Owners manage coupons over real HTTP (KAN-101): create, read, replace with If-Match, archive and
 * restore, with codes unique without regard to case and other roles kept out.
 */
class CouponE2eIT extends ApiE2eTest {

  private static final String COUPONS = "/api/v1/coupons";

  @Autowired private LocationRepository locations;
  @Autowired private TransactionTemplate transactions;

  @Test
  void owner_createsChangesArchivesAndRestoresCoupons() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant);
    ApiSession owner = signedIn(tenant, Role.OWNER);

    JsonNode created = create(owner, coupon("Lunch20", Map.of("locationIds", List.of(location))));
    String path = "%s/%s".formatted(COUPONS, created.get("id").asString());
    assertThat(new BigDecimal(created.get("percentOff").asString())).isEqualByComparingTo("20");
    assertThat(created.get("locationIds").get(0).asString()).isEqualTo(location.toString());
    assertThat(created.get("usesCount").asInt()).isZero();

    owner
        .send(
            HttpMethod.PUT,
            path,
            coupon("LUNCH25", Map.of("percentOff", "25", "maxUsesPerCustomer", 1)),
            ifMatch(created))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LUNCH25")
        .jsonPath("$.maxUsesPerCustomer")
        .isEqualTo(1)
        .jsonPath("$.locationIds.length()")
        .isEqualTo(0);
    owner
        .send(HttpMethod.POST, "%s/archive".formatted(path), null, ifMatch(created))
        .expectStatus()
        .isEqualTo(412);
    owner
        .send(HttpMethod.POST, "%s/archive".formatted(path), null, anyVersion())
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.archivedAt")
        .exists();
    owner
        .get("%s?archived=true".formatted(COUPONS))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].code")
        .isEqualTo("LUNCH25");
    owner
        .get(COUPONS)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.page.totalElements")
        .isEqualTo(0);
    owner
        .send(HttpMethod.POST, "%s/restore".formatted(path), null, anyVersion())
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.archivedAt")
        .doesNotExist();
    owner.get(path).expectStatus().isOk().expectHeader().exists(HttpHeaders.ETAG);
  }

  @Test
  void owner_isRefusedDuplicateCodesTermsThatDoNotFitAndMissingItems() {
    Tenant tenant = newTenant();
    ApiSession owner = signedIn(tenant, Role.OWNER);
    create(owner, coupon("SAVE10", Map.of()));

    owner
        .post(COUPONS, coupon("save10", Map.of()))
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("COUPON_CODE_TAKEN");
    owner
        .post(COUPONS, coupon("BOTH", Map.of("amountOff", "5.00")))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("COUPON_TERMS_INVALID");
    owner
        .post(COUPONS, coupon("NOITEM", Map.of("itemIds", List.of(UUID.randomUUID()))))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("COUPON_TARGET_NOT_FOUND");
    owner
        .post(COUPONS, coupon("TWO WORDS", Map.of()))
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("VALIDATION_FAILED");
  }

  @Test
  void list_staysInCodeOrder_whateverSortIsAskedFor() {
    ApiSession owner = signedIn(newTenant(), Role.OWNER);
    create(owner, coupon("ZEST", Map.of()));
    create(owner, coupon("APPLE", Map.of()));

    for (String sort : List.of("code,desc", "nonsense", "scopes.targetId", "id nulls first")) {
      owner
          .get("%s?sort=%s".formatted(COUPONS, sort))
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.content[0].code")
          .isEqualTo("APPLE");
    }
  }

  @Test
  void manager_cannotManageCoupons() {
    Tenant tenant = newTenant();
    ApiSession manager = signedIn(tenant, Role.MANAGER);

    manager.get(COUPONS).expectStatus().isForbidden();
    manager.post(COUPONS, coupon("NOPE", Map.of())).expectStatus().isForbidden();
  }

  private ApiSession signedIn(Tenant tenant, Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  /** A 20 percent coupon with the given code, changed by the extra properties. */
  private static Map<String, Object> coupon(String code, Map<String, Object> extra) {
    Map<String, Object> body = new HashMap<>();
    body.put("code", code);
    body.put("type", "PERCENTAGE");
    body.put("percentOff", "20");
    body.put("validFrom", "2027-01-01T00:00:00Z");
    body.putAll(extra);
    return body;
  }

  private static JsonNode create(ApiSession session, Map<String, Object> body) {
    byte[] response =
        session
            .post(COUPONS, body)
            .expectStatus()
            .isCreated()
            .expectHeader()
            .exists(HttpHeaders.ETAG)
            .expectBody()
            .returnResult()
            .getResponseBody();
    return JsonMapper.shared().readTree(response);
  }

  private static Consumer<HttpHeaders> ifMatch(JsonNode coupon) {
    return headers -> headers.setIfMatch("\"%d\"".formatted(coupon.get("version").asLong()));
  }

  private static Consumer<HttpHeaders> anyVersion() {
    return headers -> headers.set(HttpHeaders.IF_MATCH, "*");
  }

  private UUID saveLocation(Tenant tenant) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status ->
                locations
                    .save(
                        new Location(
                            "main",
                            "Main Street",
                            new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
                            "+12125550123",
                            ZoneId.of("America/New_York"),
                            Currency.getInstance("USD"),
                            "MS-"))
                    .getId()));
  }
}

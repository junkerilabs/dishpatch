package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.platform.domain.Tenant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * An administrator looks after a restaurant's menu from inside it (KAN-352), over real HTTP: adds,
 * reorders and, with a reason, removes. Another restaurant's menu stays as it was.
 */
class OperatorMenuE2eIT extends ApiE2eTest {

  private static final String CATEGORIES = "/api/v1/menu/categories";

  @Test
  void administrator_addsReordersAndRemoves_inThatRestaurantOnly() {
    Tenant tenant = newTenant();
    ApiSession admin = inside(tenant, OperatorRole.ADMIN);
    String lunch = create(admin, "Lunch");
    String drinks = create(admin, "Drinks");
    ApiSession elsewhere = inside(newTenant(), OperatorRole.ADMIN);
    create(elsewhere, "Dessert");

    admin
        .send(
            HttpMethod.PUT,
            "%s/order".formatted(CATEGORIES),
            Map.of("categoryIds", List.of(drinks, lunch)),
            headers -> {})
        .expectStatus()
        .isNoContent();
    archive(admin, lunch, null)
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("OPERATOR_REASON_REQUIRED");
    archive(admin, lunch, "Closed").expectStatus().is2xxSuccessful();
    // From inside another restaurant the category does not exist.
    archive(elsewhere, drinks, "Closed").expectStatus().isNotFound();

    admin
        .get(CATEGORIES)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].name")
        .isEqualTo("Drinks");
    elsewhere
        .get(CATEGORIES)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.length()")
        .isEqualTo(1)
        .jsonPath("$[0].name")
        .isEqualTo("Dessert");
  }

  private static String create(ApiSession operator, String name) {
    return operator
        .post(CATEGORIES, Map.of("name", name))
        .expectStatus()
        .isCreated()
        .expectBody(Map.class)
        .returnResult()
        .getResponseBody()
        .get("id")
        .toString();
  }

  private static ResponseSpec archive(ApiSession operator, String category, String reason) {
    return operator.send(
        HttpMethod.POST,
        "%s/%s/archive".formatted(CATEGORIES, category),
        null,
        headers -> {
          headers.set(HttpHeaders.IF_MATCH, "*");
          if (reason != null) {
            headers.set("X-Operator-Reason", reason);
          }
        });
  }
}

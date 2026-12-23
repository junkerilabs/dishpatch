package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.security.crypto.password.PasswordEncoder;

/** An operator adds a category, the storefront lists it, and a location is put in it (KAN-160). */
class LocationCategoryE2eIT extends ApiE2eTest {

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @Test
  void operator_addsCategoryAndAssignsLocation() {
    String email = newEmail();
    operators.saveAndFlush(
        new Operator(
            email, passwordEncoder.encode(PASSWORD), TestData.fullName(), OperatorRole.ADMIN));
    Tenant restaurant = newTenant();
    ApiSession operator = browser(restaurant);
    operator.signInAsOperator(email, PASSWORD);
    String name = "Dumplings %s".formatted(UUID.randomUUID().toString().substring(0, 8));

    String category =
        operator
            .post("/api/v1/platform/location-categories", Map.of("name", name))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("id")
            .toString();
    new ApiSession(client, restaurant.getSlug())
        .get("/api/v1/location-categories")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[?(@.id == '%s')].name".formatted(category))
        .isEqualTo(List.of(name));

    String locations = "/api/v1/platform/tenants/%s/locations".formatted(restaurant.getId());
    String location =
        operator
            .post(
                locations,
                Map.of(
                    "slug", "dock",
                    "name", "Dock",
                    "address",
                        Map.of(
                            "line1", "2 Pier Rd",
                            "city", "Boston",
                            "region", "MA",
                            "postalCode", "02110",
                            "countryCode", "US"),
                    "phone", "+16175550124",
                    "timeZone", "America/New_York",
                    "currency", "USD",
                    "orderPrefix", "DK-"))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("id")
            .toString();
    operator
        .send(
            HttpMethod.PUT,
            "%s/%s/categories".formatted(locations, location),
            Map.of("categoryIds", List.of(category)),
            headers -> {})
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].name")
        .isEqualTo(name);
  }
}

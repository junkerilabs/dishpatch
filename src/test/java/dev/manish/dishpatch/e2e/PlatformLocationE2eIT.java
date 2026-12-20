package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.security.crypto.password.PasswordEncoder;

/** An operator opens, archives and restores a tenant's location (KAN-159). */
class PlatformLocationE2eIT extends ApiE2eTest {

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @Test
  void operator_opensArchivesAndRestoresLocation() {
    String email = "ops-" + UUID.randomUUID() + "@example.com";
    operators.saveAndFlush(new Operator(email, passwordEncoder.encode(PASSWORD), "Olga"));
    Tenant restaurant = newTenant();
    ApiSession operator = browser(restaurant);
    operator.signInAsOperator(email, PASSWORD);
    String locations = "/api/v1/platform/tenants/" + restaurant.getId() + "/locations";

    String id =
        operator
            .post(
                locations,
                Map.of(
                    "slug", "harbor",
                    "name", "Harbor",
                    "address",
                        Map.of(
                            "line1", "1 Pier Rd",
                            "city", "Boston",
                            "region", "MA",
                            "postalCode", "02110",
                            "countryCode", "US"),
                    "phone", "+16175550123",
                    "timeZone", "America/New_York",
                    "currency", "USD",
                    "orderPrefix", "HB-"))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("id")
            .toString();

    operator
        .send(HttpMethod.DELETE, locations + "/" + id, null, headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isNoContent();
    operator
        .get(locations + "/archived")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].slug")
        .isEqualTo("harbor");
    operator
        .post(locations + "/" + id + "/restore", null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.name")
        .isEqualTo("Harbor");
    operator.get(locations + "/" + id).expectStatus().isOk();
  }
}

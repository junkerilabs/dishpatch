package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.platform.domain.Tenant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

/** Saved delivery addresses over real HTTP: KAN-72. */
class AddressE2eIT extends ApiE2eTest {

  @Test
  void customer_savesChangesAndRemovesAnAddress() {
    Tenant tenant = newTenant();
    ApiSession browser = browser(tenant);
    String email = newEmail();
    browser
        .post("/api/v1/auth/register", Map.of("email", email, "password", PASSWORD, "name", "Ana"))
        .expectStatus()
        .isAccepted();
    confirmEmail(browser, email);
    browser.signIn(email, PASSWORD);

    String id =
        browser
            .post("/api/v1/me/addresses", address("Home"))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("id")
            .toString();

    browser
        .send(
            HttpMethod.PUT,
            "/api/v1/me/addresses/%s".formatted(id),
            address("Flat"),
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.label")
        .isEqualTo("Flat")
        .jsonPath("$.isDefault")
        .isEqualTo(true);

    browser
        .send(HttpMethod.DELETE, "/api/v1/me/addresses/%s".formatted(id), null, headers -> {})
        .expectStatus()
        .isNoContent();
    browser.get("/api/v1/me/addresses").expectBody().jsonPath("$.content").isEmpty();

    for (int saved = 0; saved < 50; saved++) {
      browser.post("/api/v1/me/addresses", address("Home")).expectStatus().isCreated();
    }
    browser
        .post("/api/v1/me/addresses", address("Home"))
        .expectStatus()
        .isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("ADDRESS_LIMIT_REACHED");
  }

  private static Map<String, Object> address(String label) {
    return Map.of(
        "label", label,
        "line1", "1 Main St",
        "city", "Austin",
        "region", "TX",
        "postalCode", "78701",
        "countryCode", "US",
        "isDefault", false);
  }
}

package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.FakeImageStore;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

/** A manager uploads a location photo, which the storefront shows (KAN-82). */
class LocationImageE2eIT extends ApiE2eTest {

  @Autowired private FakeImageStore store;

  @Test
  void manager_uploadsAndAttachesPhoto_andVisitorsSeeIt() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    String location =
        owner
            .post(
                "/api/v1/admin/locations",
                Map.of(
                    "slug", "main",
                    "name", "Main",
                    "address",
                        Map.of(
                            "line1", "1 Main St",
                            "city", "Austin",
                            "region", "TX",
                            "postalCode", "78701",
                            "countryCode", "US"),
                    "phone", "+15125550123",
                    "timeZone", "America/Chicago",
                    "currency", "USD",
                    "orderPrefix", "M-"))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("id")
            .toString();
    String folder =
        owner
            .post("/api/v1/admin/locations/" + location + "/image-uploads", null)
            .expectStatus()
            .isOk()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("folder")
            .toString();
    store.upload(folder + "/front", "jpg", 50_000, 1200, 800);

    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/locations/" + location + "/image",
            Map.of("publicId", folder + "/front"),
            headers -> {})
        .expectStatus()
        .isOk();

    browser(tenant)
        .get("/api/v1/locations/" + location)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.imageUrl")
        .isEqualTo("https://res.cloudinary.example/" + folder + "/front.jpg");
  }
}

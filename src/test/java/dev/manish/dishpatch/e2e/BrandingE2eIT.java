package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;

/** An owner brands the storefront, which a visitor's client configuration shows (KAN-80). */
class BrandingE2eIT extends ApiE2eTest {

  @Test
  void owner_setsBranding_andVisitorsSeeIt() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    ApiSession visitor = browser(tenant);
    visitor
        .get("/api/v1/client-config")
        .expectBody()
        .jsonPath("$.branding.brandColor")
        .doesNotExist();

    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/branding",
            Map.of("brandColor", "#2e86de", "termsUrl", "https://example.com/terms"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .isOk();

    visitor
        .get("/api/v1/client-config")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.branding.brandColor")
        .isEqualTo("#2e86de")
        .jsonPath("$.legal.termsUrl")
        .isEqualTo("https://example.com/terms");
  }
}

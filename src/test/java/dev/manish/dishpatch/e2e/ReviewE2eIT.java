package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestLocations;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * An owner enters a customer's review, a shopper reads it on the storefront, and the owner hides it
 * again, over real HTTP (KAN-148).
 */
class ReviewE2eIT extends ApiE2eTest {

  @Autowired private DataSource dataSource;

  @Test
  void owner_addsReview_shopperReadsIt_ownerHidesIt() {
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    ApiSession shopper = browser(tenant);
    UUID locationId = TestLocations.insert(JdbcClient.create(dataSource), tenant.getId());
    String reviews = "/api/v1/locations/%s/reviews".formatted(locationId);

    String review =
        owner
            .post(
                reviews,
                Map.of(
                    "reviewerName", "Priya S.",
                    "rating", 5,
                    "body", "Best momo in town.",
                    "reviewedAt", "2026-11-02T18:30:00Z",
                    "source", "GOOGLE"))
            .expectStatus()
            .isCreated()
            .expectHeader()
            .valueEquals(HttpHeaders.ETAG, "\"0\"")
            .returnResult()
            .getResponseHeaders()
            .getLocation()
            .getPath();

    shopper
        .get(reviews)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].reviewerName")
        .isEqualTo("Priya S.")
        .jsonPath("$.content[0].rating")
        .isEqualTo(5);

    owner
        .send(
            HttpMethod.PATCH,
            review,
            Map.of("hidden", true),
            headers -> {
              headers.setContentType(MediaType.valueOf("application/merge-patch+json"));
              headers.setIfMatch("\"0\"");
            })
        .expectStatus()
        .isOk();

    shopper.get(reviews).expectStatus().isOk().expectBody().jsonPath("$.content").isEmpty();

    owner
        .post(
            reviews,
            Map.of(
                "reviewerName",
                "Priya S.",
                "rating",
                5,
                "reviewedAt",
                Instant.now().plus(Duration.ofDays(2)).toString(),
                "source",
                "GOOGLE"))
        .expectStatus()
        .isBadRequest();
    owner
        .get("/api/v1/audit-events?action=REVIEW_HIDDEN")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.page.totalElements")
        .isEqualTo(1);
  }
}

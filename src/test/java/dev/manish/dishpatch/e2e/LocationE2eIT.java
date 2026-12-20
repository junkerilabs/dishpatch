package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.transaction.support.TransactionTemplate;

/** The storefront's location reads over real HTTP: KAN-74 (public locations and HTTP caching). */
class LocationE2eIT extends ApiE2eTest {

  @Autowired private LocationRepository locations;
  @Autowired private TransactionTemplate transactions;

  @Test
  void visitor_listsLocationsReadsOneAndRevalidatesWithItsEtag() {
    Tenant tenant = newTenant();
    UUID id = saveLocation(tenant);
    ApiSession visitor = browser(tenant);

    visitor
        .get("/api/v1/locations")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].id")
        .isEqualTo(id.toString())
        .jsonPath("$.content[0].openNow")
        .isEqualTo(false);

    String etag =
        visitor
            .get("/api/v1/locations/%s".formatted(id))
            .expectStatus()
            .isOk()
            .expectHeader()
            .valueEquals(HttpHeaders.CACHE_CONTROL, "max-age=60, public")
            .expectBody()
            .jsonPath("$.weeklyHours[0].day")
            .isEqualTo("MONDAY")
            .returnResult()
            .getResponseHeaders()
            .getETag();
    assertThat(etag).isNotBlank();

    visitor
        .send(
            HttpMethod.GET,
            "/api/v1/locations/%s".formatted(id),
            null,
            headers -> headers.setIfNoneMatch(etag))
        .expectStatus()
        .isNotModified();
  }

  @Test
  void visitor_ofAnotherRestaurant_cannotReadTheLocation() {
    UUID id = saveLocation(newTenant());

    browser(newTenant()).get("/api/v1/locations/%s".formatted(id)).expectStatus().isNotFound();
  }

  private UUID saveLocation(Tenant tenant) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              Location location =
                  new Location(
                      "main",
                      "Main",
                      new PostalAddress("1 Main St", null, "Austin", "TX", "78701", "US"),
                      "+15125550123",
                      ZoneId.of("America/Chicago"),
                      Currency.getInstance("USD"),
                      "M-");
              // A one-minute window is shorter than the 30 minute last order buffer, so it
              // never takes orders and openNow is false whenever the test runs.
              location.replaceWeeklyHours(
                  List.of(
                      new OpeningWindow(DayOfWeek.MONDAY, LocalTime.of(3, 0), LocalTime.of(3, 1))));
              return locations.save(location).getId();
            }));
  }
}

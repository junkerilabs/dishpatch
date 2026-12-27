package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestStaff;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.BodyContentSpec;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Locations over real HTTP: KAN-74 (public locations and HTTP caching) and KAN-76 (staff location
 * management), KAN-81 (closing early) and when a location next closes.
 */
class LocationE2eIT extends ApiE2eTest {

  private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");

  @Autowired private LocationRepository locations;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;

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

  @Test
  void owner_opensLocationSetsItsHoursAndTheStorefrontShowsThem() {
    Tenant tenant = newTenant();
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);

    String id =
        owner
            .post(
                "/api/v1/admin/locations",
                Map.of(
                    "slug", "riverside",
                    "name", "Riverside",
                    "address",
                        Map.of(
                            "line1", "9 River Rd",
                            "city", "Austin",
                            "region", "TX",
                            "postalCode", "78701",
                            "countryCode", "US"),
                    "phone", "+15125550123",
                    "timeZone", "America/Chicago",
                    "currency", "USD",
                    "orderPrefix", "RV-"))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("id")
            .toString();

    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/locations/%s/hours".formatted(id),
            Map.of(
                "windows",
                List.of(Map.of("day", "SATURDAY", "opensAt", "10:00:00", "closesAt", "16:00:00"))),
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();

    browser(tenant)
        .get("/api/v1/locations/%s".formatted(id))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.name")
        .isEqualTo("Riverside")
        .jsonPath("$.weeklyHours[0].day")
        .isEqualTo("SATURDAY");

    owner.post("/api/v1/admin/locations/%s/closure".formatted(id), Map.of()).expectStatus().isOk();
    browser(tenant)
        .get("/api/v1/locations/%s".formatted(id))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.openNow")
        .isEqualTo(false);
  }

  @Test
  void manager_savesHoursAgain_keepingChangingRemovingAndAddingWindows() {
    Tenant tenant = newTenant();
    String email = newEmail();
    UUID managerId = saveUser(tenant, email, Role.MANAGER).getId();
    UUID location = saveLocation(tenant);
    TestStaff.assign(JdbcClient.create(dataSource), tenant.getId(), managerId, location);
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);
    Map<String, String> monday = window("MONDAY", "11:00:00", "14:00:00");
    Map<String, String> friday = window("FRIDAY", "17:00:00", "22:00:00");

    String saved = saveHours(manager, location, "*", List.of(monday, friday));
    String again = saveHours(manager, location, saved, List.of(monday, friday));
    Map<String, String> fridayLater = window("FRIDAY", "17:00:00", "23:00:00");
    String later = saveHours(manager, location, again, List.of(monday, fridayLater));
    // Another manager who read the hours before the closing time moved may not overwrite it.
    manager
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/locations/%s/hours".formatted(location),
            Map.of("windows", List.of(monday, friday)),
            headers -> headers.set(HttpHeaders.IF_MATCH, again))
        .expectStatus()
        .isEqualTo(HttpStatus.PRECONDITION_FAILED);
    Map<String, String> sunday = window("SUNDAY", "10:00:00", "15:00:00");
    saveHours(manager, location, later, List.of(sunday, fridayLater));
    manager
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/locations/%s/hours".formatted(location),
            Map.of("windows", List.of(friday, fridayLater)),
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isBadRequest();

    browser(tenant)
        .get("/api/v1/locations/%s".formatted(location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.weeklyHours.length()")
        .isEqualTo(2)
        .jsonPath("$.weeklyHours[0].day")
        .isEqualTo("FRIDAY")
        .jsonPath("$.weeklyHours[0].closesAt")
        .isEqualTo("23:00:00")
        .jsonPath("$.weeklyHours[1].day")
        .isEqualTo("SUNDAY");
  }

  private static Map<String, String> window(String day, String opensAt, String closesAt) {
    return Map.of("day", day, "opensAt", opensAt, "closesAt", closesAt);
  }

  private static String saveHours(
      ApiSession session, UUID location, String version, List<Map<String, String>> windows) {
    return session
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/locations/%s/hours".formatted(location),
            Map.of("windows", windows),
            headers -> headers.set(HttpHeaders.IF_MATCH, version))
        .expectStatus()
        .isOk()
        .returnResult(Void.class)
        .getResponseHeaders()
        .getETag();
  }

  @Test
  void manager_withoutGoogleKeys_getsNoMapKeyAndClearGeocodingAnswer() {
    Tenant tenant = newTenant();
    String email = newEmail();
    UUID managerId = saveUser(tenant, email, Role.MANAGER).getId();
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);
    UUID locationId = saveLocation(tenant);
    TestStaff.assign(JdbcClient.create(dataSource), tenant.getId(), managerId, locationId);
    String id = locationId.toString();

    manager
        .get("/api/v1/admin/locations/%s/maps-config".formatted(id))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.browserKey")
        .doesNotExist();
    manager
        .post("/api/v1/admin/locations/%s/geocode".formatted(id), Map.of())
        .expectStatus()
        .isEqualTo(503)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("MAPS_NOT_CONFIGURED");
  }

  @Test
  void manager_postsAnnouncement_andVisitorSeesIt() {
    Tenant tenant = newTenant();
    String email = newEmail();
    UUID managerId = saveUser(tenant, email, Role.MANAGER).getId();
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);
    UUID locationId = saveLocation(tenant);
    TestStaff.assign(JdbcClient.create(dataSource), tenant.getId(), managerId, locationId);
    String id = locationId.toString();

    manager
        .post(
            "/api/v1/admin/locations/%s/announcements".formatted(id),
            Map.of("title", "Holiday hours", "body", "Closed Monday\nOpen late Friday"))
        .expectStatus()
        .isCreated();

    browser(tenant)
        .get("/api/v1/locations/%s/announcements".formatted(id))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].title")
        .isEqualTo("Holiday hours")
        .jsonPath("$[0].body")
        .isEqualTo("Closed Monday\nOpen late Friday");
  }

  @Test
  void owner_postsWeekdayOffer_andVisitorSeesItOnlyOnItsDays() {
    Tenant tenant = newTenant();
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    String id = saveLocation(tenant).toString();
    String announcements = "/api/v1/admin/locations/%s/announcements".formatted(id);
    // Three days away, so the test never meets that day at midnight in any time zone.
    DayOfWeek notToday = ZonedDateTime.now(ZoneOffset.UTC).getDayOfWeek().plus(3);
    owner
        .post(
            announcements,
            Map.of("title", "Later this week", "daysOfWeek", List.of(notToday), "priority", 9))
        .expectStatus()
        .isCreated();

    owner
        .post(
            announcements,
            Map.of(
                "title", "Momo deal",
                "type", "OFFER",
                "daysOfWeek", Stream.of(DayOfWeek.values()).filter(d -> d != notToday).toList(),
                "promoCode", "MOMO10",
                "button", Map.of("label", "See the menu", "path", "/menu")))
        .expectStatus()
        .isCreated();
    owner
        .post(
            announcements,
            Map.of(
                "title",
                "Elsewhere",
                "button",
                Map.of("label", "Go", "path", "https://elsewhere.example")))
        .expectStatus()
        .isBadRequest();

    browser(tenant)
        .get("/api/v1/locations/%s/announcements".formatted(id))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.length()")
        .isEqualTo(1)
        .jsonPath("$[0].type")
        .isEqualTo("OFFER")
        .jsonPath("$[0].placement")
        .isEqualTo("HOME_PAGE")
        .jsonPath("$[0].frequency")
        .isEqualTo("ONCE_PER_VISIT")
        .jsonPath("$[0].promoCode")
        .isEqualTo("MOMO10")
        .jsonPath("$[0].button.path")
        .isEqualTo("/menu");
  }

  @Test
  void visitor_ofAlwaysOpenRestaurant_readsNoClosingTimeUntilOneDateIsClosed() {
    Tenant tenant = newTenant();
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    UUID id = saveLocation(tenant);
    openEveryDay(owner, id, "00:00:00", "00:00:00");

    readLocation(tenant, id)
        .jsonPath("$.openNow")
        .isEqualTo(true)
        .jsonPath("$.nextClosing")
        .doesNotExist();
    browser(tenant)
        .get("/api/v1/locations")
        .expectBody()
        .jsonPath("$.content[0].openNow")
        .isEqualTo(true)
        .jsonPath("$.content[0].nextClosing")
        .doesNotExist();

    LocalDate closed = LocalDate.now(CHICAGO).plusDays(4);
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/locations/%s/special-hours/%s".formatted(id, closed),
            Map.of("note", "Holiday"),
            headers -> {})
        .expectStatus()
        .isNoContent();
    readLocation(tenant, id)
        .jsonPath("$.nextClosing")
        .value(
            String.class,
            closing ->
                assertThat(Instant.parse(closing))
                    .isEqualTo(closed.atStartOfDay(CHICAGO).toInstant()));
  }

  @ParameterizedTest(name = "{0} to {1}")
  @CsvSource({"05:00:00,23:00:00", "05:00:00,01:00:00"})
  void visitor_ofRestaurantThatClosesEveryDay_readsItsNextClosingTime(String opens, String closes) {
    Tenant tenant = newTenant();
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    UUID id = saveLocation(tenant);
    openEveryDay(owner, id, opens, closes);
    ZonedDateTime before = ZonedDateTime.now(CHICAGO);

    readLocation(tenant, id)
        .jsonPath("$.nextClosing")
        .value(
            String.class,
            closing -> {
              ZonedDateTime local = Instant.parse(closing).atZone(CHICAGO);
              assertThat(local).isAfter(before).isBefore(before.plusDays(1).plusHours(2));
              assertThat(local.toLocalTime()).isEqualTo(LocalTime.parse(closes));
            });
  }

  @Test
  void manager_ofNoLocation_cannotChangeOne_butOwnerCan() {
    Tenant tenant = newTenant();
    String managerEmail = newEmail();
    saveUser(tenant, managerEmail, Role.MANAGER);
    ApiSession manager = browser(tenant);
    manager.signIn(managerEmail, PASSWORD);
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    String closure = "/api/v1/admin/locations/%s/closure".formatted(saveLocation(tenant));

    manager
        .get("/api/v1/admin/locations")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content")
        .isEmpty();
    manager
        .post(closure, Map.of())
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOCATION_NOT_ASSIGNED");
    owner.post(closure, Map.of()).expectStatus().isOk();
  }

  private BodyContentSpec readLocation(Tenant tenant, UUID id) {
    return browser(tenant)
        .get("/api/v1/locations/%s".formatted(id))
        .expectStatus()
        .isOk()
        .expectBody();
  }

  private static void openEveryDay(ApiSession owner, UUID id, String opens, String closes) {
    List<Map<String, String>> windows =
        Stream.of(DayOfWeek.values())
            .map(day -> Map.of("day", day.name(), "opensAt", opens, "closesAt", closes))
            .toList();
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/locations/%s/hours".formatted(id),
            Map.of("windows", windows),
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();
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
                      CHICAGO,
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

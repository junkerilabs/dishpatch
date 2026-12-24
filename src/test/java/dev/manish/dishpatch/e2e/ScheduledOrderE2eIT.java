package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationSettings;
import dev.manish.dishpatch.location.domain.LocationSettings.PaymentMethods;
import dev.manish.dishpatch.location.domain.LocationSettings.ScheduledOrders;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Orders for a later time over real HTTP (KAN-298). The location opens only on the day after
 * tomorrow, 10:00 to 14:00, so it is always closed when the test runs: a guest lists its times,
 * places an order for one, and reads it back with its email; every other time is refused.
 */
class ScheduledOrderE2eIT extends ApiE2eTest {

  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private TransactionTemplate transactions;

  private final LocalDate openDay = LocalDate.now(NEW_YORK).plusDays(2);
  private Tenant tenant;
  private UUID location;
  private OrderMenu menu;

  @BeforeEach
  void openLocationWithMenu() {
    tenant = newTenant();
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              location = locations.save(locationOpenOnOneDay()).getId();
              menu = OrderMenu.save(categories, items, groups);
              return null;
            }));
  }

  @Test
  void guest_listsTheTimes_andOrdersForOne_whileTheLocationIsClosed() {
    ApiSession guest = browser(tenant);
    JsonNode offered = json(guest.get(timesPath("fulfillment=PICKUP")).expectStatus().isOk());

    assertThat(offered.get("timeZone").asString()).isEqualTo(NEW_YORK.getId());
    assertThat(offered.get("date").asString()).isEqualTo(openDay.toString());
    // Seven days from today, which is a day later when New York passes midnight mid-test.
    assertThat(offered.get("lastDate").asString())
        .isIn(openDay.plusDays(5).toString(), openDay.plusDays(6).toString());
    // 30 minutes of preparation after opening at 10:00, then every quarter hour to 14:00.
    assertThat(offered.get("times")).hasSize(15);
    Instant first = Instant.parse(offered.get("times").get(0).asString());
    assertThat(first).isEqualTo(at(openDay, "10:30"));
    assertThat(
            json(guest
                    .get(timesPath("fulfillment=PICKUP&date=%s".formatted(openDay.plusDays(1))))
                    .expectStatus()
                    .isOk())
                .get("times"))
        .isEmpty();

    String email = TestData.email();
    JsonNode placed = json(place(guest, "later-1", order(email, first)).expectStatus().isCreated());

    assertThat(Instant.parse(placed.get("requestedTime").asString())).isEqualTo(first);
    String shown =
        DateTimeFormatter.ofPattern("EEEE, MMMM d 'at' h:mm a z", Locale.US)
            .format(first.atZone(NEW_YORK));
    assertThat(
            Mailbox.text(
                mailbox()
                    .await(
                        "Your order %s is placed".formatted(placed.get("orderNumber").asString()),
                        email)))
        .contains("Pickup on %s".formatted(shown));
    JsonNode found =
        json(
            guest
                .get("/api/v1/orders/lookup/%s".formatted(placed.get("guestToken").asString()))
                .expectStatus()
                .isOk());
    assertThat(Instant.parse(found.get("requestedTime").asString())).isEqualTo(first);
    assertThat(Instant.parse(staffOrders().get(0).get("requestedTime").asString()))
        .isEqualTo(first);
  }

  @Test
  void everyOtherTime_isRefusedWithItsOwnCode_atTheCartAndAtCheckout() {
    Instant now = Instant.now();
    refused(now.minusSeconds(3600), "REQUESTED_TIME_TOO_SOON");
    refused(now.plusSeconds(60), "REQUESTED_TIME_TOO_SOON");
    refused(at(openDay.plusDays(7), "12:00"), "REQUESTED_TIME_TOO_FAR_AHEAD");
    refused(at(openDay, "15:00"), "REQUESTED_TIME_NOT_AVAILABLE");
    refused(at(openDay, "10:15"), "REQUESTED_TIME_NOT_AVAILABLE");

    place(browser(tenant), "now-1", order(TestData.email(), null))
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOCATION_CLOSED");
    // Paused through the API, which also evicts the storefront's cached copy.
    update(
            signedInOwner(),
            Map.of(
                "scheduledOrders",
                Map.of("enabled", true, "daysAhead", 7),
                "acceptingOrders",
                false))
        .expectStatus()
        .isOk();
    place(browser(tenant), "paused-1", order(TestData.email(), at(openDay, "12:00")))
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOCATION_CLOSED");
  }

  @Test
  void owner_turnsSchedulingOff_andTheStorefrontStopsTakingLaterTimes() {
    ApiSession owner = signedInOwner();

    update(owner, Map.of("scheduledOrders", Map.of("enabled", true, "daysAhead", 31)))
        .expectStatus()
        .isBadRequest();
    JsonNode on =
        json(
            update(owner, Map.of("scheduledOrders", Map.of("enabled", true, "daysAhead", 3)))
                .expectStatus()
                .isOk());
    assertThat(on.get("settings").get("scheduledOrders").get("daysAhead").asInt()).isEqualTo(3);
    JsonNode shown =
        json(browser(tenant).get("/api/v1/locations/%s".formatted(location)).expectStatus().isOk());
    assertThat(shown.get("scheduledOrders").get("enabled").asBoolean()).isTrue();

    // Only the switch: the days ahead go back to the default.
    JsonNode defaults =
        json(
            update(owner, Map.of("scheduledOrders", Map.of("enabled", true)))
                .expectStatus()
                .isOk());
    assertThat(defaults.get("settings").get("scheduledOrders").get("daysAhead").asInt())
        .isEqualTo(14);

    // Left out, scheduling is off.
    update(owner, Map.of()).expectStatus().isOk();
    refused(at(openDay, "12:00"), "SCHEDULED_ORDERS_NOT_OFFERED");
    assertThat(
            json(browser(tenant).get(timesPath("fulfillment=PICKUP")).expectStatus().isOk())
                .get("times"))
        .isEmpty();
  }

  @Test
  void times_unknownFulfillmentOrAnotherRestaurantsLocation_areRefused() {
    browser(tenant).get(timesPath("fulfillment=DRONE")).expectStatus().isBadRequest();
    browser(tenant).get(timesPath("date=2027-01-01")).expectStatus().isBadRequest();
    browser(newTenant()).get(timesPath("fulfillment=PICKUP")).expectStatus().isNotFound();
    // The location does not deliver, so it has no delivery times.
    assertThat(
            json(browser(tenant).get(timesPath("fulfillment=DELIVERY")).expectStatus().isOk())
                .get("times"))
        .isEmpty();
  }

  /** The time is refused with the same code when the cart is checked and when it is ordered. */
  private void refused(Instant requested, String code) {
    ApiSession guest = browser(tenant);
    guest
        .post(
            "/api/v1/locations/%s/cart-check".formatted(location),
            Map.of(
                "fulfillment", "PICKUP", "lines", lines(), "requestedTime", requested.toString()))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo(code);
    place(guest, UUID.randomUUID().toString(), order(TestData.email(), requested))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo(code);
  }

  private JsonNode staffOrders() {
    return json(signedInOwner().get("/api/v1/orders").expectStatus().isOk()).get("orders");
  }

  private ApiSession signedInOwner() {
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    return owner;
  }

  /** Replaces the location's details with these changes; scheduling is left out unless given. */
  private ResponseSpec update(ApiSession owner, Map<String, Object> changes) {
    String path = "/api/v1/admin/locations/%s".formatted(location);
    String etag =
        owner
            .get(path)
            .expectStatus()
            .isOk()
            .returnResult(Void.class)
            .getResponseHeaders()
            .getETag();
    Map<String, Object> body =
        new HashMap<>(
            Map.ofEntries(
                Map.entry("name", "Main Street"),
                Map.entry(
                    "address",
                    Map.of(
                        "line1", "1 Main St",
                        "city", "New York",
                        "region", "NY",
                        "postalCode", "10001",
                        "countryCode", "US")),
                Map.entry("phone", "+12125550123"),
                Map.entry("timeZone", NEW_YORK.getId()),
                Map.entry("taxRate", "0.08"),
                Map.entry("restaurantFee", "0.00"),
                Map.entry("deliveryFee", "0.00"),
                Map.entry("minOrderAmount", "0.00"),
                Map.entry("preparationMinutes", 30),
                Map.entry("lastOrderBufferMinutes", 0),
                Map.entry("acceptsPickup", true),
                Map.entry("acceptsDelivery", false),
                Map.entry("acceptingOrders", true),
                Map.entry(
                    "paymentMethods",
                    Map.of("online", true, "cashOnDelivery", false, "cashOnPickup", true)),
                Map.entry("tips", Map.of("enabled", true, "percentages", List.of(10))),
                Map.entry("socialLinks", Map.of()),
                Map.entry("sendOrderEmails", true)));
    body.putAll(changes);
    return owner.send(HttpMethod.PUT, path, body, headers -> headers.setIfMatch(etag));
  }

  private ResponseSpec place(ApiSession session, String key, Map<String, Object> body) {
    return session.send(
        HttpMethod.POST,
        "/api/v1/locations/%s/orders".formatted(location),
        body,
        headers -> headers.set(IdempotentRequest.HEADER, key));
  }

  private Map<String, Object> order(String email, Instant requested) {
    Map<String, Object> body =
        new HashMap<>(
            Map.of(
                "fulfillment",
                "PICKUP",
                "paymentMethod",
                "CASH_ON_PICKUP",
                "lines",
                lines(),
                "guest",
                Map.of("name", TestData.fullName(), "email", email, "phone", "+12125550123")));
    if (requested != null) {
      body.put("requestedTime", requested.toString());
    }
    return body;
  }

  private List<Map<String, Object>> lines() {
    return List.of(Map.of("itemId", menu.colaId(), "quantity", 1));
  }

  private String timesPath(String query) {
    return "/api/v1/locations/%s/order-times?%s".formatted(location, query);
  }

  private Location locationOpenOnOneDay() {
    Location saved =
        new Location(
            "main-street",
            "Main Street",
            new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
            "+12125550123",
            NEW_YORK,
            Currency.getInstance("USD"),
            "MS-");
    saved.replaceWeeklyHours(
        List.of(
            new OpeningWindow(openDay.getDayOfWeek(), LocalTime.of(10, 0), LocalTime.of(14, 0))));
    saved.changeSettings(
        new LocationSettings(
            new PaymentMethods(true, false, true), null, null, true, new ScheduledOrders(true, 7)));
    return saved;
  }

  private static Instant at(LocalDate date, String time) {
    return ZonedDateTime.of(date, LocalTime.parse(time), NEW_YORK).toInstant();
  }

  private static JsonNode json(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }
}

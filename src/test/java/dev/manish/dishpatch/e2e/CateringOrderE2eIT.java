package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationSettings;
import dev.manish.dishpatch.location.domain.LocationSettings.PaymentMethods;
import dev.manish.dishpatch.location.domain.LocationSettings.ScheduledOrders;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.OfferedFor;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.order.OrderPaid;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Catering orders over real HTTP (KAN-304). The location hands catering over on one weekday, five
 * days from now, 10:00 to 14:00, with two days' notice: a guest lists its times, orders trays for
 * one and is held to every limit; guests racing for the last places on a day never get more than
 * there are; and staff see, move and cancel catering orders as catering.
 */
class CateringOrderE2eIT extends ApiE2eTest {

  private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");

  @Autowired private LocationRepository locations;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private TransactionTemplate transactions;
  @Autowired private ApplicationEventPublisher events;
  @Autowired private DataSource dataSource;

  private final LocalDate day = LocalDate.now(CHICAGO).plusDays(5);
  private Tenant tenant;
  private UUID location;
  private UUID tray;
  private UUID everyday;
  private ApiSession owner;

  @BeforeEach
  void cateringLocation() {
    tenant = newTenant();
    location = TestLocations.insert(JdbcClient.create(dataSource), tenant.getId());
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              Location row = locations.findById(location).orElseThrow();
              row.replaceWeeklyHours(
                  List.of(
                      new OpeningWindow(
                          day.getDayOfWeek(), LocalTime.of(9, 0), LocalTime.of(20, 0))));
              row.changeSettings(
                  new LocationSettings(
                      new PaymentMethods(true, false, true),
                      null,
                      null,
                      true,
                      ScheduledOrders.OFF));
              UUID category = categories.save(MenuCategory.brandWide("Trays", "", 0)).getId();
              MenuItem momo =
                  MenuItem.brandWide(category, "Momo tray", "", new BigDecimal("20.00"), 0);
              momo.cater(OfferedFor.CATERING, 5, 200);
              tray = items.save(momo).getId();
              everyday =
                  items
                      .save(MenuItem.brandWide(category, "Cola", "", new BigDecimal("2.50"), 1))
                      .getId();
              return null;
            }));
    stripeAccounts.connect(tenant, location, true);
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    owner = browser(tenant);
    owner.signIn(email, PASSWORD);
  }

  @Test
  void guest_ordersCateringForLater_andItIsMarkedEverywhere() {
    cater(null, 0);
    ApiSession guest = browser(tenant);
    JsonNode offered =
        json(
            guest
                .get(
                    "/api/v1/locations/%s/order-times?fulfillment=PICKUP&catering=true"
                        .formatted(location))
                .expectStatus()
                .isOk());
    assertThat(offered.get("date").asString()).isEqualTo(day.toString());
    assertThat(offered.get("times")).hasSize(17);
    Instant first = Instant.parse(offered.get("times").get(0).asString());
    assertThat(first).isEqualTo(at(day, "10:00"));

    String email = TestData.email();
    JsonNode placed = json(place(order(email, first, 60)).expectStatus().isCreated());

    final String id = placed.get("id").asString();
    assertThat(placed.get("catering").asBoolean()).isTrue();
    assertThat(placed.at("/lines/0/quantity").asInt()).isEqualTo(60);
    assertThat(placed.at("/totals/subtotal").asString()).isEqualTo("1200.00");

    // The payment arrives, as Stripe's webhook would tell it.
    pay(id);
    String number = placed.get("orderNumber").asString();
    assertThat(Mailbox.text(mailbox().await("Your order %s is placed".formatted(number), email)))
        .contains("Catering pickup on %s".formatted(shown(first)));
    JsonNode listed =
        json(owner.get("/api/v1/orders/upcoming").expectStatus().isOk()).get("orders").get(0);
    assertThat(listed.get("id").asString()).isEqualTo(id);
    assertThat(listed.get("catering").asBoolean()).isTrue();
    // The ticket prints the catering preparation time, three hours, before the order is wanted.
    assertThat(Instant.parse(listed.get("kitchenAt").asString())).isEqualTo(at(day, "07:00"));
    JsonNode sold = json(owner.get("/api/v1/orders/analytics").expectStatus().isOk());
    assertThat(sold.at("/days/0/orders").asInt()).isEqualTo(1);
    assertThat(sold.at("/days/0/cateringOrders").asInt()).isEqualTo(1);
    assertThat(sold.at("/days/0/cateringSales").asString())
        .isEqualTo(sold.at("/days/0/sales").asString());

    // Staff can move it to a catering time only, and the customer hears of it as catering.
    move(id, at(day, "15:00")).expectStatus().isEqualTo(422);
    JsonNode moved = json(move(id, at(day, "13:00")).expectStatus().isOk());
    assertThat(moved.get("catering").asBoolean()).isTrue();
    assertThat(
            Mailbox.text(mailbox().await("Your order %s has a new time".formatted(number), email)))
        .contains("Catering for %s".formatted(shown(at(day, "13:00"))));
  }

  @Test
  void orderOutsideTheLimits_isRefusedWithItsOwnCode() {
    Instant noon = at(day, "12:00");
    refused(order(TestData.email(), noon, 5), 422, "CATERING_NOT_OFFERED");
    cater(null, 0);

    refused(order(TestData.email(), null, 5), 422, "CATERING_TIME_MISSING");
    refused(
        order(TestData.email(), at(day.minusDays(4), "12:00"), 5), 422, "REQUESTED_TIME_TOO_SOON");
    refused(
        order(TestData.email(), at(day.plusDays(28), "12:00"), 5),
        422,
        "REQUESTED_TIME_TOO_FAR_AHEAD");
    refused(order(TestData.email(), at(day, "18:00"), 5), 422, "REQUESTED_TIME_NOT_AVAILABLE");
    refused(order(TestData.email(), noon, 4), 422, "CATERING_QUANTITY_INVALID");
    refused(order(TestData.email(), noon, 5), 422, "BELOW_MINIMUM_ORDER");
    refused(order(TestData.email(), noon, 151), 422, "ABOVE_MAXIMUM_ORDER");
    Map<String, Object> cash = order(TestData.email(), noon, 10);
    cash.put("paymentMethod", "CASH_ON_PICKUP");
    refused(cash, 422, "PAYMENT_METHOD_NOT_ACCEPTED");
    Map<String, Object> cola = order(TestData.email(), noon, 10);
    cola.put("lines", List.of(Map.of("itemId", everyday, "quantity", 60)));
    refused(cola, 422, "ITEM_NOT_ON_MENU");

    // Everyday ordering is as it was: no catering items, and at most 50 of anything.
    Map<String, Object> everydayTray = order(TestData.email(), noon, 10);
    everydayTray.remove("catering");
    everydayTray.remove("requestedTime");
    place(everydayTray).expectStatus().is4xxClientError();
    cola.remove("catering");
    place(cola).expectStatus().isBadRequest();
    assertThat(orders()).isZero();
  }

  @Test
  void guestsRacingForTheLastPlaces_neverGetMoreThanThereAre_andCancellingGivesOneBack()
      throws Exception {
    int places = 2;
    int guests = 6;
    cater(places, 0);
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(guests);
    List<Integer> statuses = new ArrayList<>();
    try {
      List<Future<Integer>> answers = new ArrayList<>();
      for (int i = 0; i < guests; i++) {
        Map<String, Object> order = order(TestData.email(), at(day, "12:00"), 10);
        answers.add(
            pool.submit(() -> {
              start.await();
              return place(order).returnResult(String.class).getStatus().value();
            }));
      }
      start.countDown();
      for (Future<Integer> answer : answers) {
        statuses.add(answer.get());
      }
    } finally {
      pool.shutdownNow();
    }

    assertThat(statuses).containsOnly(201, 409).filteredOn(status -> status == 201).hasSize(places);
    assertThat(orders()).isEqualTo(places);
    // The limit is per day: the same weekday a week later still has its places.
    JsonNode later =
        json(
            place(order(TestData.email(), at(day.plusDays(7), "12:00"), 10))
                .expectStatus()
                .isCreated());
    pay(later.get("id").asString());
    move(later.get("id").asString(), at(day, "13:00"))
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("CATERING_DAY_FULL");

    refused(order(TestData.email(), at(day, "12:00"), 10), 409, "CATERING_DAY_FULL");
    String placed =
        JdbcClient.create(dataSource)
            .sql("select id from orders where location_id = :location and catering_date = :day")
            .param("location", location)
            .param("day", day)
            .query(UUID.class)
            .list()
            .getFirst()
            .toString();
    owner
        .send(
            HttpMethod.PATCH,
            "/api/v1/orders/%s/status".formatted(placed),
            Map.of("status", "CANCELLED", "reason", "The event is off"),
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();
    place(order(TestData.email(), at(day, "12:00"), 10)).expectStatus().isCreated();
  }

  /** Turns catering on: 100.00 to 3000.00 an order, three hours in the kitchen. */
  private void cater(Integer ordersPerDay, int version) {
    Map<String, Object> settings =
        new HashMap<>(
            Map.of(
                "enabled",
                true,
                "hours",
                List.of(
                    Map.of(
                        "day", day.getDayOfWeek(), "opensAt", "10:00:00", "closesAt", "14:00:00")),
                "minNoticeDays",
                2,
                "daysAhead",
                25,
                "preparationMinutes",
                180,
                "minOrderAmount",
                "110.00",
                "maxOrderAmount",
                "3000.00"));
    if (ordersPerDay != null) {
      settings.put("maxOrdersPerDay", ordersPerDay);
    }
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/locations/%s/catering-settings".formatted(location),
            settings,
            headers -> headers.setIfMatch("\"%d\"".formatted(version)))
        .expectStatus()
        .isOk();
  }

  private void pay(String orderId) {
    UUID id = UUID.fromString(orderId);
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              JdbcClient.create(dataSource)
                  .sql("update orders set payment_status = 'PAID' where id = :id")
                  .param("id", id)
                  .update();
              events.publishEvent(new OrderPaid(id, location));
              return null;
            }));
  }

  private long orders() {
    return JdbcClient.create(dataSource)
        .sql("select count(*) from orders where location_id = :location")
        .param("location", location)
        .query(Long.class)
        .single();
  }

  /** Moves a paid order, which the location accepted by itself, so its version is 1. */
  private ResponseSpec move(String orderId, Instant requested) {
    return owner.send(
        HttpMethod.PATCH,
        "/api/v1/orders/%s/requested-time".formatted(orderId),
        Map.of("requestedTime", requested.toString()),
        headers -> headers.setIfMatch("\"1\""));
  }

  private void refused(Map<String, Object> order, int status, String code) {
    place(order).expectStatus().isEqualTo(status).expectBody().jsonPath("$.code").isEqualTo(code);
  }

  private ResponseSpec place(Map<String, Object> order) {
    return browser(tenant)
        .send(
            HttpMethod.POST,
            "/api/v1/locations/%s/orders".formatted(location),
            order,
            headers -> headers.set(IdempotentRequest.HEADER, UUID.randomUUID().toString()));
  }

  private Map<String, Object> order(String email, Instant requested, int trays) {
    Map<String, Object> order =
        new HashMap<>(
            Map.of(
                "fulfillment",
                "PICKUP",
                "paymentMethod",
                "ONLINE",
                "catering",
                true,
                "lines",
                List.of(Map.of("itemId", tray, "quantity", trays)),
                "guest",
                Map.of("name", TestData.fullName(), "email", email, "phone", "+12125550123")));
    if (requested != null) {
      order.put("requestedTime", requested.toString());
    }
    return order;
  }

  private static String shown(Instant time) {
    return DateTimeFormatter.ofPattern("EEEE, MMMM d 'at' h:mm a z", Locale.US)
        .format(time.atZone(CHICAGO));
  }

  private static Instant at(LocalDate date, String time) {
    return ZonedDateTime.of(date, LocalTime.parse(time), CHICAGO).toInstant();
  }

  private static JsonNode json(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }
}

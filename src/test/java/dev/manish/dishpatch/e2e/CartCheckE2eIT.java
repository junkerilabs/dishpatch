package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The storefront checks a cart over real HTTP without signing in (KAN-95): a good cart comes back
 * priced, and each broken rule comes back as a problem document whose code says which.
 */
class CartCheckE2eIT extends ApiE2eTest {

  private static final String ITEMS = "/api/v1/menu/items";

  @Autowired private LocationRepository locations;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private TransactionTemplate transactions;

  private Tenant tenant;
  private UUID location;
  private ApiSession owner;
  private String curry;
  private String hot;
  private String spice;
  private String lassi;
  private String samosa;

  @BeforeEach
  void openLocationWithMenu() {
    tenant = newTenant();
    location = saveOpenLocation(tenant);
    stripeAccounts.connect(tenant, location, true);
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    JsonNode group =
        created(
            owner,
            "/api/v1/menu/modifier-groups",
            Map.of(
                "name",
                "Spice",
                "minChoices",
                1,
                "maxChoices",
                1,
                "choices",
                List.of(Map.of("name", "Mild"), Map.of("name", "Hot", "priceDelta", "0.50"))));
    spice = group.get("id").asString();
    hot = group.get("choices").get(1).get("id").asString();
    String mains =
        created(owner, "/api/v1/menu/categories", Map.of("name", "Mains")).get("id").asString();
    curry = item(owner, mains, "Curry", "9.50");
    lassi = item(owner, mains, "Lassi", "4.00");
    samosa = item(owner, mains, "Samosa", "3.00");
    owner
        .send(
            HttpMethod.PUT,
            "%s/%s/modifier-groups".formatted(ITEMS, curry),
            Map.of("groupIds", List.of(spice)),
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isOk();
    owner
        .send(
            HttpMethod.PUT,
            "%s/%s/availability".formatted(ITEMS, samosa),
            Map.of("availability", "SOLD_OUT"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isOk();
    owner
        .post(
            "/api/v1/admin/locations/%s/delivery-zones".formatted(location),
            Map.of(
                "name", "Downtown",
                "kind", "AREA",
                "deliveryFee", "2.50",
                "boundary",
                    List.of(
                        Map.of("latitude", 30.26, "longitude", -97.75),
                        Map.of("latitude", 30.26, "longitude", -97.73),
                        Map.of("latitude", 30.28, "longitude", -97.73),
                        Map.of("latitude", 30.28, "longitude", -97.75))))
        .expectStatus()
        .isCreated();
  }

  @Test
  void guest_checksGoodPickupAndDeliveryCarts_andGetsThemPriced() {
    check(pickup(line(curry, 2, List.of(hot)), line(lassi, 1, List.of())))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.fulfillment")
        .isEqualTo("PICKUP")
        .jsonPath("$.lines[0].itemName")
        .isEqualTo("Curry")
        .jsonPath("$.lines[0].choices[0].groupName")
        .isEqualTo("Spice")
        .jsonPath("$.lines[0].choices[0].choiceName")
        .isEqualTo("Hot")
        .jsonPath("$.lines[0].unitPrice.amount")
        .isEqualTo("10.00")
        .jsonPath("$.lines[0].lineTotal.amount")
        .isEqualTo("20.00")
        .jsonPath("$.subtotal.amount")
        .isEqualTo("24.00")
        .jsonPath("$.deliveryFee.amount")
        .isEqualTo("0.00")
        .jsonPath("$.deliveryZoneId")
        .doesNotExist();

    check(delivery(30.27, line(lassi, 3, List.of())))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.deliveryFee.amount")
        .isEqualTo("2.50")
        .jsonPath("$.deliveryZoneId")
        .exists();
  }

  /** Downtown costs 2.50 from 10.00 up; the second zone takes any order, for more (KAN-281). */
  @Test
  void whereZonesOverlap_theCartPaysTheCheapestOneItIsBigEnoughFor() {
    owner
        .post(
            "/api/v1/admin/locations/%s/delivery-zones".formatted(location),
            Map.of(
                "name", "Small orders",
                "kind", "AREA",
                "deliveryFee", "6.00",
                "minOrderAmount", "0.00",
                "boundary",
                    List.of(
                        Map.of("latitude", 30.26, "longitude", -97.75),
                        Map.of("latitude", 30.26, "longitude", -97.73),
                        Map.of("latitude", 30.28, "longitude", -97.73),
                        Map.of("latitude", 30.28, "longitude", -97.75))))
        .expectStatus()
        .isCreated();

    check(delivery(30.27, line(lassi, 1, List.of())))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.deliveryFee.amount")
        .isEqualTo("6.00");
    check(delivery(30.27, line(lassi, 3, List.of())))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.deliveryFee.amount")
        .isEqualTo("2.50");
  }

  @Test
  void brokenCarts_areRefused_eachWithItsOwnCode() {
    refused(delivery(30.40, line(lassi, 3, List.of())), 422, "OUTSIDE_DELIVERY_ZONES");
    refused(
        Map.of("fulfillment", "DELIVERY", "lines", List.of(line(lassi, 3, List.of()))),
        422,
        "DELIVERY_PLACE_MISSING");
    refused(pickup(line(samosa, 4, List.of())), 409, "ITEM_SOLD_OUT");
    refused(pickup(line(UUID.randomUUID().toString(), 1, List.of())), 422, "ITEM_NOT_ON_MENU")
        .jsonPath("$.itemId")
        .exists();
    refused(pickup(line(curry, 2, List.of())), 422, "CHOICE_COUNT_INVALID")
        .jsonPath("$.groupId")
        .isEqualTo(spice)
        .jsonPath("$.minChoices")
        .isEqualTo(1);
    refused(pickup(line(lassi, 3, List.of(hot))), 422, "CHOICE_NOT_OFFERED");
    refused(pickup(line(curry, 1, List.of(hot, hot))), 422, "CHOICE_REPEATED");
    refused(pickup(line(lassi, 1, List.of())), 422, "BELOW_MINIMUM_ORDER")
        .jsonPath("$.minOrderAmount")
        .isEqualTo("10.00");
  }

  @Test
  void badBodies_controlCharacters_unknownLocations_andAnotherRestaurantsLocation_areRefused() {
    browser(tenant)
        .post(path(location), pickup(line(lassi, 0, List.of())))
        .expectStatus()
        .isBadRequest();
    browser(tenant)
        .post(path(location), Map.of("fulfillment", "PICKUP", "lines", List.of()))
        .expectStatus()
        .isBadRequest();
    Map<String, Object> nullByte = new HashMap<>(line(lassi, 1, List.of()));
    nullByte.put("specialInstructions", "Less sugar\u0000");
    browser(tenant).post(path(location), pickup(nullByte)).expectStatus().isBadRequest();
    browser(tenant)
        .post(path(UUID.randomUUID()), pickup(line(lassi, 3, List.of())))
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("NOT_FOUND");
    browser(newTenant())
        .post(path(location), pickup(line(lassi, 3, List.of())))
        .expectStatus()
        .isNotFound();
  }

  @Test
  void aPlacedOrdersIds_fillTheSameCartAgain_andTheOrderStaysReadableOnceItsItemIsGone() {
    Map<String, Object> order = new HashMap<>(pickup(line(curry, 2, List.of(hot))));
    order.put("paymentMethod", "ONLINE");
    order.put(
        "guest",
        Map.of("name", TestData.fullName(), "email", TestData.email(), "phone", "+12125550123"));
    JsonNode placed =
        JsonMapper.shared()
            .readTree(
                browser(tenant)
                    .send(
                        HttpMethod.POST,
                        "/api/v1/locations/%s/orders".formatted(location),
                        order,
                        headers -> headers.set(IdempotentRequest.HEADER, "again-1"))
                    .expectStatus()
                    .isCreated()
                    .expectBody()
                    .returnResult()
                    .getResponseBody());
    JsonNode bought = placed.get("lines").get(0);
    Map<String, Object> again =
        pickup(
            line(
                bought.get("itemId").asString(),
                bought.get("quantity").asInt(),
                List.of(bought.get("modifiers").get(0).get("choiceId").asString())));

    check(again)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.lines[0].itemName")
        .isEqualTo("Curry")
        .jsonPath("$.lines[0].choices[0].choiceName")
        .isEqualTo("Hot")
        .jsonPath("$.subtotal.amount")
        .isEqualTo("20.00");

    owner
        .send(
            HttpMethod.POST,
            "%s/%s/archive".formatted(ITEMS, curry),
            Map.of(),
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .is2xxSuccessful();
    refused(again, 422, "ITEM_NOT_ON_MENU");
    owner
        .get("/api/v1/orders/%s".formatted(placed.get("id").asString()))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.lines[0].itemId")
        .isEqualTo(curry)
        .jsonPath("$.lines[0].itemName")
        .isEqualTo("Curry");
  }

  private RestTestClient.BodyContentSpec refused(Map<String, ?> body, int status, String code) {
    return check(body)
        .expectStatus()
        .isEqualTo(status)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo(code);
  }

  private RestTestClient.ResponseSpec check(Map<String, ?> body) {
    return browser(tenant).post(path(location), body);
  }

  private static String path(UUID locationId) {
    return "/api/v1/locations/%s/cart-check".formatted(locationId);
  }

  private static Map<String, Object> line(String itemId, int quantity, List<String> choiceIds) {
    return Map.of("itemId", itemId, "quantity", quantity, "choiceIds", choiceIds);
  }

  @SafeVarargs
  private static Map<String, Object> pickup(Map<String, Object>... lines) {
    return Map.of("fulfillment", "PICKUP", "lines", List.of(lines));
  }

  private static Map<String, Object> delivery(double latitude, Map<String, Object> line) {
    return Map.of(
        "fulfillment",
        "DELIVERY",
        "delivery",
        Map.of("point", Map.of("latitude", latitude, "longitude", -97.74)),
        "lines",
        List.of(line));
  }

  private static String item(ApiSession owner, String category, String name, String price) {
    return created(owner, ITEMS, Map.of("categoryId", category, "name", name, "price", price))
        .get("id")
        .asString();
  }

  private static JsonNode created(ApiSession session, String path, Map<String, ?> body) {
    return JsonMapper.shared()
        .readTree(
            session
                .post(path, body)
                .expectStatus()
                .isCreated()
                .expectBody()
                .returnResult()
                .getResponseBody());
  }

  private UUID saveOpenLocation(Tenant owner) {
    return TwoTenants.as(
        owner,
        () ->
            transactions.execute(status -> {
              Location saved =
                  new Location(
                      "main",
                      "Main",
                      new PostalAddress("1 Congress Ave", null, "Austin", "TX", "78701", "US"),
                      "+15125550123",
                      ZoneId.of("America/Chicago"),
                      Currency.getInstance("USD"),
                      "M-");
              // Open every hour of every day with no last-order buffer, so the test never meets
              // closing time.
              saved.replaceWeeklyHours(
                  Arrays.stream(DayOfWeek.values())
                      .map(day -> new OpeningWindow(day, LocalTime.MIDNIGHT, LocalTime.MIDNIGHT))
                      .toList());
              BigDecimal zero = new BigDecimal("0.00");
              saved.changeOrderingRules(
                  new OrderingRules(
                      zero,
                      zero,
                      new BigDecimal("4.00"),
                      new BigDecimal("10.00"),
                      null,
                      null,
                      30,
                      null,
                      null,
                      0,
                      true,
                      true));
              return locations.save(saved).getId();
            }));
  }
}

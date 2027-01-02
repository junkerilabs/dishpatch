package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/**
 * Discounts that come off an order by themselves, on the website and at the till (KAN-519). A cola
 * is 2.50, a burger 9.50, tax 8% and the restaurant fee 1.00.
 */
class AutomaticDiscountE2eIT extends TillE2eTest {

  private static final String DISCOUNTS = "/api/v1/automatic-discounts";

  private ApiSession guest;

  @BeforeEach
  void takeCashOnline() {
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              var saved = locations.findById(location).orElseThrow();
              CheckoutE2eIT.takeCash(saved);
              return locations.save(saved);
            }));
    guest = browser(tenant);
  }

  @Test
  void owner_makesChangesAndSwitchesOffDiscounts() {
    JsonNode made =
        json(
            owner
                .post(
                    DISCOUNTS,
                    bogo(
                        "Cola for two",
                        Map.of(
                            "daysOfWeek", List.of("TUESDAY", "MONDAY"),
                            "startsAt", "16:00",
                            "endsAt", "18:00",
                            "startsOn", "2027-01-01",
                            "endsOn", "2027-02-01",
                            "locationIds", List.of(location),
                            "maxPerOrder", 2)))
                .expectStatus()
                .isCreated());
    final String path = DISCOUNTS + "/" + made.get("id").asString();
    assertThat(made.get("name").asString()).isEqualTo("Cola for two");
    assertThat(made.get("startsAt").asString()).isEqualTo("16:00:00");
    assertThat(made.get("itemIds").get(0).asString()).isEqualTo(menu.colaId().toString());

    Map<String, Object> wrong = percent("Too much", "101");
    refused(owner.post(DISCOUNTS, wrong), 400, "VALIDATION_FAILED");
    Map<String, Object> nowhere = percent("Nowhere", "10");
    nowhere.put("onWebsite", false);
    nowhere.put("onTill", false);
    refused(owner.post(DISCOUNTS, nowhere), 400, "VALIDATION_FAILED");
    Map<String, Object> mixed = percent("Mixed", "10");
    mixed.put("amountOff", "1.00");
    refused(owner.post(DISCOUNTS, mixed), 422, "DISCOUNT_TERMS_INVALID");
    Map<String, Object> unknown = percent("Unknown dish", "10");
    unknown.put("itemIds", List.of(UUID.randomUUID()));
    refused(owner.post(DISCOUNTS, unknown), 422, "DISCOUNT_TARGET_NOT_FOUND");

    JsonNode changed =
        json(
            owner
                .send(
                    HttpMethod.PUT,
                    path,
                    percent("Ten off", "10"),
                    headers -> headers.setIfMatch("\"0\""))
                .expectStatus()
                .isOk());
    assertThat(changed.get("type").asString()).isEqualTo("PERCENT_OFF");
    assertThat(changed.has("startsAt")).isFalse();
    assertThat(read(owner, DISCOUNTS).get("content")).hasSize(1);

    send(owner, HttpMethod.POST, path + "/archive", null).expectStatus().is2xxSuccessful();
    assertThat(takeAndRead(2).get("totals").get("discount").asString()).isEqualTo("0.00");
    send(owner, HttpMethod.POST, path + "/restore", null).expectStatus().is2xxSuccessful();
    assertThat(takeAndRead(2).get("totals").get("discount").asString()).isEqualTo("0.50");

    manager.get(DISCOUNTS).expectStatus().isForbidden();
    guest.get(DISCOUNTS).expectStatus().isUnauthorized();
  }

  @Test
  void guestOnTheWebsite_seesItBeforePaying_andPaysThat() {
    make(bogo("Buy one cola, get one free", Map.of()));
    Map<String, Object> cart = cart(Map.of(menu.colaId(), 3, menu.burgerId(), 1));

    JsonNode quote =
        json(
            guest
                .post("/api/v1/locations/%s/order-quotes".formatted(location), quoteOf(cart))
                .expectStatus()
                .isOk());

    // 17.00 of food less a cola: 14.50, 1.16 tax and the 1.00 fee.
    assertThat(quote.get("subtotal").asString()).isEqualTo("17.00");
    assertThat(quote.get("discount").asString()).isEqualTo("2.50");
    assertThat(quote.get("tax").asString()).isEqualTo("1.16");
    assertThat(quote.get("total").asString()).isEqualTo("16.66");
    assertThat(quote.at("/automaticDiscounts/0/name").asString())
        .isEqualTo("Buy one cola, get one free");
    assertThat(quote.at("/automaticDiscounts/0/amount").asString()).isEqualTo("2.50");

    JsonNode placed = json(place(cart).expectStatus().isCreated());
    for (Map.Entry<String, JsonNode> part : quote.properties()) {
      assertThat(placed.get("totals").get(part.getKey()))
          .as(part.getKey())
          .isEqualTo(part.getValue());
    }
    JsonNode cola = lineWith(placed, menu.colaId());
    assertThat(cola.at("/automaticDiscount/units").asInt()).isEqualTo(1);
    assertThat(lineWith(placed, menu.burgerId()).has("automaticDiscount")).isFalse();

    // What is for the till only is not for the website, and the other way round.
    Map<String, Object> tillOnly = percent("Till only", "50");
    tillOnly.put("onWebsite", false);
    make(tillOnly);
    assertThat(json(place(cart).expectStatus().isCreated()).at("/totals/discount").asString())
        .isEqualTo("2.50");
    assertThat(takeAndRead(2).at("/totals/discount").asString()).isEqualTo("2.50");
    assertThat(takeAndRead(1).at("/totals/discount").asString()).isEqualTo("1.25");
  }

  /** The cola is free once it is on an order that is large enough without it. */
  @Test
  void freeItem_isFreeOnce_onAnOrderThatIsLargeEnoughWithoutIt() {
    make(
        Map.of(
            "name",
            "Free cola over $9",
            "type",
            "FREE_ITEM",
            "freeItemId",
            menu.colaId(),
            "minimumSpend",
            "9.00",
            "onWebsite",
            true,
            "onTill",
            true));

    // A burger for 9.50 and two colas, of which one is free.
    JsonNode placed =
        json(place(cart(Map.of(menu.colaId(), 2, menu.burgerId(), 1))).expectStatus().isCreated());
    assertThat(placed.at("/totals/automaticDiscounts/0/name").asString())
        .isEqualTo("Free cola over $9");
    assertThat(placed.at("/totals/discount").asString()).isEqualTo("2.50");
    assertThat(lineWith(placed, menu.colaId()).at("/automaticDiscount/units").asInt()).isOne();

    // Nothing is added by itself, and three colas for 7.50 are too little.
    JsonNode burger = json(place(cart(Map.of(menu.burgerId(), 1))).expectStatus().isCreated());
    assertThat(burger.at("/totals/discount").asString()).isEqualTo("0.00");
    assertThat(burger.get("lines")).hasSize(1);
    assertThat(takeAndRead(3).at("/totals/discount").asString()).isEqualTo("0.00");
    assertThat(takeAndRead(5).at("/totals/discount").asString()).isEqualTo("2.50");
  }

  @Test
  void code_countsOnlyWhenItSavesMore_andIsNotSpentOtherwise() {
    make(amount("Two off five", "2.00", "5.00"));
    String small = coupon("10");
    final String large = coupon("90");
    Map<String, Object> cart = cart(Map.of(menu.colaId(), 2));

    cart.put("couponCode", small);
    refused(place(cart), 422, "COUPON_SAVES_LESS");
    refused(
        guest.post("/api/v1/locations/%s/order-quotes".formatted(location), quoteOf(cart)),
        422,
        "COUPON_SAVES_LESS");
    cart.put("couponCode", large);
    JsonNode placed = json(place(cart).expectStatus().isCreated());
    assertThat(placed.at("/totals/discount").asString()).isEqualTo("4.50");
    assertThat(placed.get("totals").has("automaticDiscounts")).isFalse();
    assertThat(uses(small)).isZero();
    assertThat(uses(large)).isOne();
  }

  /** At the till a code that saves more takes the place, until the dishes make it save less. */
  @Test
  void codeAtTheTill_andTheDiscount_neverComeTogether() {
    make(bogo("Buy one cola, get one free", Map.of()));
    String order = take(3);
    assertThat(order(manager, order).at("/totals/discount").asString()).isEqualTo("2.50");
    refused(useCoupon(order, coupon("10")), 422, "COUPON_SAVES_LESS");

    String code = coupon("40");
    JsonNode used = json(useCoupon(order, code).expectStatus().isOk());
    assertThat(used.at("/totals/discount").asString()).isEqualTo("3.00");
    assertThat(used.get("totals").has("automaticDiscounts")).isFalse();
    assertThat(used.at("/totals/rewards/0/name").asString()).isEqualTo(code);

    JsonNode without =
        json(
            send(cashier, HttpMethod.DELETE, "/api/v1/orders/%s/coupon".formatted(order), null)
                .expectStatus()
                .isOk());
    assertThat(without.at("/totals/automaticDiscounts/0/amount").asString()).isEqualTo("2.50");
    useCoupon(order, code).expectStatus().isOk();

    // Four colas: two free ones are 5.00 and forty percent is 4.00.
    JsonNode more = json(change(order, 4).expectStatus().isOk());
    assertThat(more.at("/totals/discount").asString()).isEqualTo("5.00");
    assertThat(more.get("totals").has("rewards")).isFalse();
    assertThat(uses(code)).isZero();
  }

  @Test
  void changedOrder_isWorkedOutAgain_andTheDrawerTakesThat() {
    make(bogo("Buy one cola, get one free", Map.of()));
    JsonNode taken = takeAndRead(4);
    final String order = taken.get("id").asString();
    // Two of four: 5.00, 0.40 tax and the 1.00 fee.
    assertThat(taken.at("/totals/total").asString()).isEqualTo("6.40");
    assertThat(taken.at("/lines/0/automaticDiscount/units").asInt()).isEqualTo(2);

    JsonNode three = json(change(order, 3).expectStatus().isOk());
    assertThat(three.at("/totals/discount").asString()).isEqualTo("2.50");
    JsonNode one = json(change(order, 1).expectStatus().isOk());
    assertThat(one.at("/totals/discount").asString()).isEqualTo("0.00");
    assertThat(one.get("totals").has("automaticDiscounts")).isFalse();
    assertThat(one.at("/lines/0").has("automaticDiscount")).isFalse();
    JsonNode two = json(change(order, 2).expectStatus().isOk());
    assertThat(two.at("/totals/total").asString()).isEqualTo("3.70");

    openDrawer(manager, "0");
    payCash(manager, order, "3.70").expectStatus().isCreated();
    assertThat(order(manager, order).at("/totals/discount").asString()).isEqualTo("2.50");
  }

  /** The offer ends while the guest eats: what they ordered keeps it, what comes later does not. */
  @Test
  void offerThatChanges_countsForWhatWasOrderedBefore() {
    String path = DISCOUNTS + "/" + make(percent("Half price", "50"));
    String order = take(2);
    owner
        .send(
            HttpMethod.PUT, path, percent("Ten off", "10"), headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();

    // Staff change nothing that the guest pays: still half of two.
    assertThat(json(change(order, 2).expectStatus().isOk()).at("/totals/discount").asString())
        .isEqualTo("2.50");
    // One more at ten percent would be 0.25, but one order has one discount on all of it.
    assertThat(json(change(order, 3).expectStatus().isOk()).at("/totals/discount").asString())
        .isEqualTo("2.50");
    send(owner, HttpMethod.POST, path + "/archive", null).expectStatus().is2xxSuccessful();
    assertThat(json(change(order, 2).expectStatus().isOk()).at("/totals/discount").asString())
        .isEqualTo("2.50");
    assertThat(takeAndRead(2).at("/totals/discount").asString()).isEqualTo("0.00");
  }

  @Test
  void happyHour_isForWhatIsOrderedInIt() {
    ZoneOffset zone =
        ZoneId.of(
                TwoTenants.as(
                    tenant,
                    () ->
                        transactions.execute(status ->
                            locations.findById(location).orElseThrow().getTimeZone().toString())))
            .getRules()
            .getOffset(Instant.now());
    LocalTime now = LocalTime.now(zone).withSecond(0).withNano(0);
    Map<String, Object> on = percent("Happy hour", "50");
    on.put("startsAt", now.minusHours(1).toString());
    on.put("endsAt", now.plusHours(1).toString());
    final String path = DISCOUNTS + "/" + make(on);
    assertThat(takeAndRead(2).at("/totals/discount").asString()).isEqualTo("2.50");

    Map<String, Object> over = percent("Happy hour", "50");
    over.put("startsAt", now.minusHours(3).toString());
    over.put("endsAt", now.minusHours(1).toString());
    owner
        .send(HttpMethod.PUT, path, over, headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();
    assertThat(takeAndRead(2).at("/totals/discount").asString()).isEqualTo("0.00");
  }

  @Test
  void staffDiscounts_comeAfterIt_andEachDishHasOne() {
    make(bogo("Buy one cola, get one free", Map.of()));
    String order = take(4);
    JsonNode whole =
        json(
            send(
                    manager,
                    HttpMethod.PUT,
                    "/api/v1/orders/%s/staff-discount".formatted(order),
                    Map.of("percent", "10", "reason", "REGULAR_GUEST"))
                .expectStatus()
                .isOk());
    // Ten percent of the 5.00 that are left.
    assertThat(whole.at("/staffDiscount/amount").asString()).isEqualTo("0.50");
    assertThat(whole.at("/totals/discount").asString()).isEqualTo("5.50");

    String line = whole.at("/lines/0/lineId").asString();
    JsonNode dish =
        json(
            send(
                    manager,
                    HttpMethod.PUT,
                    "/api/v1/orders/%s/lines/%s/staff-discount".formatted(order, line),
                    Map.of("kind", "AMOUNT", "value", "1.00", "reason", "MISTAKE"))
                .expectStatus()
                .isOk());
    assertThat(dish.at("/lines/0").has("automaticDiscount")).isFalse();
    assertThat(dish.at("/totals/discount").asString()).isEqualTo("1.90");
  }

  /** Points pay for what the discount leaves, and the guest earns on what they paid. */
  @Test
  void points_comeOffWhatIsLeft_andAreEarnedOnWhatWasPaid() {
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/loyalty/settings",
            Map.ofEntries(
                Map.entry("enabled", true),
                Map.entry("pointsPerDollar", "2.00"),
                Map.entry("pointsDiscountEnabled", true),
                Map.entry("redeemPoints", 100),
                Map.entry("redeemValue", "1.00"),
                Map.entry("minRedeemPoints", 100),
                Map.entry("maxRedeemPercent", 50),
                Map.entry("signupBonus", 0),
                Map.entry("tiersEnabled", false),
                Map.entry("tierWindowMonths", 12),
                Map.entry("expiryEnabled", false),
                Map.entry("expiryMonths", 12),
                Map.entry("locationIds", List.of(location.toString()))),
            headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();
    String email = newEmail();
    UUID member = saveUser(tenant, email, Role.CUSTOMER).getId();
    owner
        .post(
            "/api/v1/loyalty/members/%s/adjustments".formatted(member),
            Map.of("points", 1000, "reason", "Welcome"))
        .expectStatus()
        .isOk();
    make(bogo("Buy one cola, get one free", Map.of()));
    String order =
        json(takeOrder(
                    cashier,
                    Map.of(
                        "lines", List.of(Map.of("itemId", menu.colaId(), "quantity", 4)),
                        "guest", Map.of("name", "Asha", "email", email)))
                .expectStatus()
                .isCreated())
            .get("id")
            .asString();

    String rewards = "/api/v1/orders/%s/rewards".formatted(order);
    // Half of the 5.00 that are left.
    assertThat(read(cashier, rewards).at("/payWithPoints/maxDiscount").asString())
        .isEqualTo("2.00");
    JsonNode used =
        json(send(cashier, HttpMethod.PUT, rewards, Map.of("points", 200)).expectStatus().isOk());
    // 10.00 less 5.00 less 2.00 is 3.00, 0.24 tax and the 1.00 fee.
    assertThat(used.at("/totals/discount").asString()).isEqualTo("7.00");
    assertThat(used.at("/totals/tax").asString()).isEqualTo("0.24");
    assertThat(used.at("/totals/total").asString()).isEqualTo("4.24");

    openDrawer(manager, "0");
    payCash(manager, order, "4.24").expectStatus().isCreated();
    for (String status : List.of("PREPARING", "READY", "SERVED")) {
      move(manager, order, Map.of("status", status)).expectStatus().isOk();
    }
    assertThat(points(member)).isEqualTo(806);
  }

  /** One dish goes back: the guest gets what they paid for it, and nothing for the free one. */
  @Test
  void refundOfOneDish_isWhatWasPaidForIt() {
    personWithPin(Role.OWNER, "7306");
    final ApiSession ownerOnTill = onTill(till, "7306");
    openDrawer(manager, "0");
    Map<String, Object> deal = bogo("Burger with a free cola", Map.of());
    deal.put("itemIds", List.of(menu.burgerId()));
    deal.put("getItemIds", List.of(menu.colaId()));
    make(deal);
    JsonNode taken =
        json(
            takeOrder(
                    cashier,
                    Map.of(
                        "lines",
                        List.of(
                            Map.of("itemId", menu.burgerId(), "quantity", 1),
                            Map.of("itemId", menu.colaId(), "quantity", 1))))
                .expectStatus()
                .isCreated());
    String order = taken.get("id").asString();
    // 9.50, 0.76 tax and the 1.00 fee.
    assertThat(taken.at("/totals/total").asString()).isEqualTo("11.26");
    payCash(manager, order, "11.26").expectStatus().isCreated();

    String cola = lineWith(taken, menu.colaId()).get("lineId").asString();
    String burger = lineWith(taken, menu.burgerId()).get("lineId").asString();
    refundDish(ownerOnTill, order, cola).expectStatus().is4xxClientError();
    refundDish(ownerOnTill, order, burger).expectStatus().isCreated();
    assertThat(order(manager, order).at("/totals/refunded").asString()).isEqualTo("10.26");
  }

  @Test
  void splitAndJoinedChecks_areEachWorkedOut() {
    make(bogo("Buy one cola, get one free", Map.of()));
    JsonNode taken = takeAndRead(4);
    String order = taken.get("id").asString();
    String line = taken.at("/lines/0/lineId").asString();

    JsonNode split =
        json(
            moveLines(order, Map.of("lines", List.of(Map.of("lineId", line, "quantity", 1))))
                .expectStatus()
                .isOk());
    assertThat(split.at("/from/totals/discount").asString()).isEqualTo("2.50");
    assertThat(split.at("/to/totals/discount").asString()).isEqualTo("0.00");

    JsonNode both =
        json(
            moveLines(split.at("/to/id").asString(), Map.of("toOrderId", order))
                .expectStatus()
                .isOk());
    assertThat(both.at("/to/totals/discount").asString()).isEqualTo("5.00");
    assertThat(both.at("/from/totals/discount").asString()).isEqualTo("0.00");
    assertThat(both.at("/from/totals").has("automaticDiscounts")).isFalse();
  }

  /** A till without a connection knows of no discount, and its guest has paid. */
  @Test
  void orderSoldOffline_costsWhatTheTillAsked() {
    make(percent("Half price", "50"));
    Map<String, Object> offline =
        Map.of(
            "id",
            UUID.randomUUID(),
            "number",
            "FC-0042",
            "takenAt",
            Instant.now().minus(Duration.ofMinutes(20)),
            "total",
            TWO_COLAS);

    JsonNode placed =
        json(
            takeOrder(
                    cashier,
                    Map.of(
                        "offline",
                        offline,
                        "lines",
                        List.of(
                            Map.of("itemId", menu.colaId(), "quantity", 2, "unitPrice", "2.50"))))
                .expectStatus()
                .isCreated());

    assertThat(placed.at("/totals/total").asString()).isEqualTo(TWO_COLAS);
    assertThat(placed.at("/offline/priceDiffers").asBoolean()).isFalse();
  }

  private String make(Map<String, Object> discount) {
    return json(owner.post(DISCOUNTS, discount).expectStatus().isCreated()).get("id").asString();
  }

  private static Map<String, Object> percent(String name, String percent) {
    return new HashMap<>(
        Map.of(
            "name",
            name,
            "type",
            "PERCENT_OFF",
            "percentOff",
            percent,
            "onWebsite",
            true,
            "onTill",
            true));
  }

  private static Map<String, Object> amount(String name, String amount, String spend) {
    return Map.of(
        "name",
        name,
        "type",
        "AMOUNT_OFF",
        "amountOff",
        amount,
        "minimumSpend",
        spend,
        "onWebsite",
        true,
        "onTill",
        true);
  }

  /** Buy one cola, get another one free. */
  private Map<String, Object> bogo(String name, Map<String, Object> more) {
    Map<String, Object> discount =
        new HashMap<>(
            Map.of(
                "name",
                name,
                "type",
                "BUY_X_GET_Y",
                "percentOff",
                "100",
                "buyQuantity",
                1,
                "getQuantity",
                1,
                "itemIds",
                List.of(menu.colaId()),
                "onWebsite",
                true,
                "onTill",
                true));
    discount.putAll(more);
    return discount;
  }

  private String coupon(String percent) {
    String code = "SAVE" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    owner
        .post(
            "/api/v1/coupons",
            Map.of(
                "code",
                code,
                "type",
                "PERCENTAGE",
                "percentOff",
                percent,
                "maxUses",
                5,
                "validFrom",
                "2026-01-01T00:00:00Z"))
        .expectStatus()
        .isCreated();
    return code;
  }

  private int uses(String code) {
    return schemaOwner
        .jdbc()
        .sql(
            """
            select count(*) from coupon_redemptions r join coupons c on c.id = r.coupon_id
            where c.code = :code and r.status <> 'RELEASED'
            """)
        .param("code", code)
        .query(Integer.class)
        .single();
  }

  private int points(UUID member) {
    return schemaOwner
        .jdbc()
        .sql("select balance from loyalty_members where user_id = :user")
        .param("user", member)
        .query(Integer.class)
        .single();
  }

  private Map<String, Object> cart(Map<UUID, Integer> dishes) {
    List<Map<String, Object>> lines = new ArrayList<>();
    dishes.forEach((item, quantity) -> lines.add(Map.of("itemId", item, "quantity", quantity)));
    return new HashMap<>(
        Map.of(
            "fulfillment",
            "PICKUP",
            "paymentMethod",
            "CASH_ON_PICKUP",
            "lines",
            lines,
            "guest",
            Map.of("name", TestData.fullName(), "email", newEmail(), "phone", "+12125550123")));
  }

  private static Map<String, Object> quoteOf(Map<String, Object> cart) {
    Map<String, Object> quote = new HashMap<>(cart);
    quote.remove("guest");
    return quote;
  }

  private ResponseSpec place(Map<String, Object> cart) {
    return withKey(guest, "/api/v1/locations/%s/orders".formatted(location), cart);
  }

  private String take(int colas) {
    return takeAndRead(colas).get("id").asString();
  }

  private JsonNode takeAndRead(int colas) {
    return json(
        takeOrder(
                cashier,
                Map.of("lines", List.of(Map.of("itemId", menu.colaId(), "quantity", colas))))
            .expectStatus()
            .isCreated());
  }

  private ResponseSpec change(String order, int quantity) {
    String line = order(manager, order).at("/lines/0/lineId").asString();
    return send(
        manager,
        HttpMethod.PUT,
        "/api/v1/orders/%s/staff-order".formatted(order),
        Map.of(
            "fulfillment",
            "FOR_HERE",
            "lines",
            List.of(Map.of("lineId", line, "quantity", quantity)),
            "takeOffReason",
            "Guest changed their mind"));
  }

  private ResponseSpec useCoupon(String order, String code) {
    return send(
        cashier, HttpMethod.PUT, "/api/v1/orders/%s/coupon".formatted(order), Map.of("code", code));
  }

  private ResponseSpec moveLines(String order, Map<String, Object> body) {
    return send(manager, HttpMethod.POST, "/api/v1/orders/%s/moved-lines".formatted(order), body);
  }

  private static ResponseSpec refundDish(ApiSession by, String order, String line) {
    return withKey(
        by,
        "/api/v1/orders/%s/cash-refunds".formatted(order),
        Map.of(
            "kind",
            "ITEMS",
            "items",
            List.of(Map.of("lineId", line, "units", 1)),
            "reason",
            "Cold food"));
  }

  private static JsonNode lineWith(JsonNode order, UUID item) {
    return order
        .get("lines")
        .valueStream()
        .filter(line -> line.get("itemId").asString().equals(item.toString()))
        .findFirst()
        .orElseThrow();
  }

  private static ResponseSpec send(ApiSession by, HttpMethod method, String path, Object body) {
    return by.send(method, path, body, headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }
}

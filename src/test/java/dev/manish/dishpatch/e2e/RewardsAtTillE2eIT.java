package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;

/**
 * Staff use a guest's points, a reward or a coupon at the till (KAN-499). An order here is four
 * colas at 2.50, 8% tax and a 1.00 restaurant fee: 11.80. 100 points are worth 5.00 and pay half of
 * an order at most.
 */
class RewardsAtTillE2eIT extends TillE2eTest {

  private String guest;
  private UUID guestId;

  @BeforeEach
  void startProgramWithMember() {
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/loyalty/settings",
            Map.ofEntries(
                Map.entry("enabled", true),
                Map.entry("pointsPerDollar", "2.00"),
                Map.entry("pointsDiscountEnabled", true),
                Map.entry("redeemPoints", 100),
                Map.entry("redeemValue", "5.00"),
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
    guest = newEmail();
    guestId = saveUser(tenant, guest, Role.CUSTOMER).getId();
    owner
        .post(
            "/api/v1/loyalty/members/%s/adjustments".formatted(guestId),
            Map.of("points", 1000, "reason", "Welcome"))
        .expectStatus()
        .isOk();
  }

  @Test
  void points_comeOffBeforeTax_goBack_andComeOffAgain() {
    String order = takeFour(guest);

    JsonNode offer = read(cashier, rewards(order));
    assertThat(offer.get("points").asInt()).isEqualTo(1000);
    assertThat(offer.get("payWithPoints").get("maxPoints").asInt()).isEqualTo(100);
    assertThat(offer.get("payWithPoints").get("maxDiscount").asString()).isEqualTo("5.00");

    refused(usePoints(order, 200), 422, "LOYALTY_POINTS_OVER_LIMIT");
    refused(usePoints(order, 150), 422, "LOYALTY_POINTS_NOT_IN_BLOCKS");
    assertThat(points()).isEqualTo(1000);

    JsonNode used = json(usePoints(order, 100).expectStatus().isOk()).get("totals");
    assertThat(used.get("discount").asString()).isEqualTo("5.00");
    assertThat(used.get("tax").asString()).isEqualTo("0.40");
    assertThat(used.get("total").asString()).isEqualTo("6.40");
    assertThat(used.get("rewards")).hasSize(1);
    assertThat(used.get("rewards").get(0).get("kind").asString()).isEqualTo("POINTS");
    assertThat(used.get("rewards").get(0).get("points").asInt()).isEqualTo(100);
    assertThat(points()).isEqualTo(900);
    // The same once more replaces it.
    usePoints(order, 100).expectStatus().isOk();
    assertThat(points()).isEqualTo(900);

    JsonNode back =
        json(send(cashier, HttpMethod.DELETE, rewards(order), null).expectStatus().isOk());
    assertThat(back.get("totals").get("total").asString()).isEqualTo("11.80");
    assertThat(back.get("totals").has("rewards")).isFalse();
    assertThat(points()).isEqualTo(1000);
    send(cashier, HttpMethod.DELETE, rewards(order), null).expectStatus().isOk();
    usePoints(order, 100).expectStatus().isOk();
    assertThat(points()).isEqualTo(900);

    // Half of one cola is less than 100 points are worth, so they go back to the guest.
    JsonNode less = json(change(order, 1).expectStatus().isOk()).get("totals");
    assertThat(less.get("discount").asString()).isEqualTo("0.00");
    assertThat(less.has("rewards")).isFalse();
    assertThat(points()).isEqualTo(1000);
  }

  /** What staff take off all of the order earns nothing, whenever they do it. */
  @Test
  void pointsOrder_earnsNothingOnWhatStaffTookOff() {
    openDrawer(manager, "0");
    String order = takeFour(guest);
    usePoints(order, 100).expectStatus().isOk();
    takeOff(order, "100").expectStatus().isOk();
    send(manager, HttpMethod.DELETE, "/api/v1/orders/%s/staff-discount".formatted(order), null)
        .expectStatus()
        .isOk();
    takeOff(order, "50").expectStatus().isOk();
    String total = order(manager, order).get("totals").get("total").asString();
    payCash(manager, order, total).expectStatus().isCreated();
    for (String status : List.of("PREPARING", "READY", "SERVED")) {
      move(manager, order, Map.of("status", status)).expectStatus().isOk();
    }

    // Two points a dollar on half of the 5.00 that the points left.
    assertThat(points()).isEqualTo(905);
  }

  private ResponseSpec takeOff(String order, String percent) {
    return send(
        manager,
        HttpMethod.PUT,
        "/api/v1/orders/%s/staff-discount".formatted(order),
        Map.of("percent", percent, "reason", "MISTAKE"));
  }

  @Test
  void pointsOrder_earnsOnTheRest_andCancelOrRefundGivesThemBack() {
    personWithPin(Role.OWNER, "7306");
    final ApiSession ownerOnTill = onTill(till, "7306");
    openDrawer(manager, "0");
    String paid = takeFour(guest);
    usePoints(paid, 100).expectStatus().isOk();
    payCash(manager, paid, "6.40").expectStatus().isCreated();
    refused(usePoints(paid, 100), 422, "REWARDS_NOT_ALLOWED");
    refused(send(cashier, HttpMethod.DELETE, rewards(paid), null), 422, "REWARDS_NOT_ALLOWED");
    for (String status : List.of("PREPARING", "READY", "SERVED")) {
      move(manager, paid, Map.of("status", status)).expectStatus().isOk();
    }
    // Two points a dollar on the 5.00 that were paid for the food.
    assertThat(points()).isEqualTo(910);

    refundCash(ownerOnTill, paid, "6.40").expectStatus().isCreated();
    assertThat(points()).isEqualTo(1000);

    String cancelled = takeFour(guest);
    usePoints(cancelled, 100).expectStatus().isOk();
    useCoupon(cancelled, coupon(1)).expectStatus().isOk();
    move(manager, cancelled, Map.of("status", "CANCELLED")).expectStatus().isOk();
    assertThat(points()).isEqualTo(1000);
  }

  @Test
  void coupon_saysWhyItDoesntCount_andComesBackWithCancelledOrder() {
    String order = takeFour(null);
    refused(useCoupon(order, "NOSUCH"), 422, "COUPON_NOT_FOUND");
    String code = coupon(1);

    JsonNode used = json(useCoupon(order, code.toLowerCase()).expectStatus().isOk()).get("totals");
    assertThat(used.get("discount").asString()).isEqualTo("1.00");
    assertThat(used.get("total").asString()).isEqualTo("10.72");
    assertThat(used.get("rewards").get(0).get("name").asString()).isEqualTo(code);
    // The same order may have it again, another one may not: it is there once.
    useCoupon(order, code).expectStatus().isOk();
    String another = takeFour(null);
    refused(useCoupon(another, code), 422, "COUPON_NOT_VALID");

    // Ten percent of more, and nothing of too little: the coupon asks for 5.00.
    JsonNode more = json(change(order, 8).expectStatus().isOk()).get("totals");
    assertThat(more.get("discount").asString()).isEqualTo("2.00");
    refused(useCoupon(takeCola(), coupon(1)), 422, "COUPON_MINIMUM_ORDER");

    move(manager, order, Map.of("status", "CANCELLED")).expectStatus().isOk();
    useCoupon(another, code).expectStatus().isOk();
    JsonNode off =
        json(send(cashier, HttpMethod.DELETE, couponOf(another), null).expectStatus().isOk());
    assertThat(off.get("totals").get("total").asString()).isEqualTo("11.80");
    useCoupon(another, code).expectStatus().isOk();
    JsonNode less = json(change(another, 1).expectStatus().isOk()).get("totals");
    assertThat(less.has("rewards")).isFalse();
    useCoupon(takeFour(null), code).expectStatus().isOk();
  }

  @Test
  void pointsUsedAtTheTill_areAuditedWithWhoseAndWhoAndWhere() {
    String order = takeFour(guest);
    usePoints(order, 100).expectStatus().isOk();

    Map<String, Object> audited =
        schemaOwner
            .jdbc()
            .sql(
                """
                select detail, actor_id, device_id from audit_events
                 where action = 'POINTS_USED_AT_TILL' and target_id = :order
                """)
            .param("order", order)
            .query()
            .singleRow();
    assertThat(audited.get("detail")).isEqualTo("100 points of user " + guestId);
    assertThat(audited.get("actor_id")).isEqualTo(staffId);
    assertThat(audited.get("device_id")).isNotNull();
  }

  @Test
  void handoverTakenBack_keepsThePointsOnTheOrder_orGivesThemBack() {
    String order =
        json(takeOrder(
                    owner,
                    Map.of(
                        "lines", List.of(Map.of("itemId", menu.colaId(), "quantity", 4)),
                        "guest", Map.of("name", "Asha", "email", guest)))
                .expectStatus()
                .isCreated())
            .get("id")
            .asString();
    usePoints(order, 100).expectStatus().isOk();
    move(owner, order, Map.of("status", "SERVED")).expectStatus().isOk();
    // Two points a dollar on the 5.00 left to pay for the food.
    assertThat(points()).isEqualTo(910);
    send(manager, HttpMethod.POST, "/api/v1/orders/%s/status/undo".formatted(order), null)
        .expectStatus()
        .isOk();

    JsonNode more = json(change(order, 5).expectStatus().isOk()).get("totals");
    assertThat(more.get("discount").asString()).isEqualTo("5.00");
    assertThat(points()).isEqualTo(910);

    JsonNode less = json(change(order, 1).expectStatus().isOk()).get("totals");
    assertThat(less.get("discount").asString()).isEqualTo("0.00");
    assertThat(points()).isEqualTo(1010);
    change(order, 4).expectStatus().isOk();
    refused(usePoints(order, 100), 422, "LOYALTY_ORDER_EARNED");
    move(manager, order, Map.of("status", "CANCELLED", "reason", "Wrong table"))
        .expectStatus()
        .isOk();
    assertThat(points()).isEqualTo(1000);
  }

  @Test
  void couponThatIsChangedLater_keepsItsTermsForTheOrderThatHasIt() {
    String code = coupon(5);
    String order = takeFour(null);
    useCoupon(order, code).expectStatus().isOk();
    JsonNode page = read(owner, "/api/v1/coupons?size=1").get("content").get(0);
    String coupon = "/api/v1/coupons/" + page.get("id").asString();
    owner
        .send(
            HttpMethod.PUT,
            coupon,
            Map.of(
                "code", code,
                "type", "PERCENTAGE",
                "percentOff", "50",
                "minimumOrder", "50.00",
                "validFrom", "2026-01-01T00:00:00Z"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "*"))
        .expectStatus()
        .isOk();

    JsonNode more = json(change(order, 8).expectStatus().isOk()).get("totals");

    // Ten percent of 20.00, as when the guest got it.
    assertThat(more.get("discount").asString()).isEqualTo("2.00");
    refused(useCoupon(takeFour(null), code), 422, "COUPON_MINIMUM_ORDER");
  }

  /** The dish's own discount first, then the coupon, the points and what is off all of it. */
  @Test
  void everythingTogether_comesOffInOneOrder() {
    String order = takeFour(guest);
    String line = order(manager, order).get("lines").get(0).get("lineId").asString();
    send(
            manager,
            HttpMethod.PUT,
            "/api/v1/orders/%s/staff-discount".formatted(order),
            Map.of("percent", "10", "reason", "REGULAR_GUEST"))
        .expectStatus()
        .isOk();
    change(order, 8).expectStatus().isOk();
    useCoupon(order, coupon(5)).expectStatus().isOk();
    usePoints(order, 100).expectStatus().isOk();

    JsonNode all =
        json(
            send(
                    manager,
                    HttpMethod.PUT,
                    "/api/v1/orders/%s/lines/%s/staff-discount".formatted(order, line),
                    Map.of("kind", "AMOUNT", "value", "4.00", "reason", "MISTAKE"))
                .expectStatus()
                .isOk());

    // 20.00 less 4.00 is 16.00, less 1.60 is 14.40, less 5.00 is 9.40, less 0.94 is 8.46.
    assertThat(all.get("staffDiscount").get("amount").asString()).isEqualTo("0.94");
    assertThat(all.get("totals").get("discount").asString()).isEqualTo("11.54");
    assertThat(all.get("totals").get("rewards").get(0).get("amount").asString()).isEqualTo("1.60");
    assertThat(points()).isEqualTo(900);
  }

  @Test
  void reward_isBoughtWithPoints_andNamedOnTheOrder() {
    String id =
        json(owner
                .post(
                    "/api/v1/loyalty/rewards",
                    Map.of(
                        "name",
                        "Free cola",
                        "type",
                        "FREE_ITEM",
                        "menuItemId",
                        menu.colaId(),
                        "pointsCost",
                        300,
                        "locationIds",
                        List.of(),
                        "active",
                        true,
                        "displayOrder",
                        0))
                .expectStatus()
                .isCreated())
            .get("id")
            .asString();
    String order = takeFour(guest);
    JsonNode offered = read(cashier, rewards(order)).get("rewards").get(0);
    assertThat(offered.get("available").asBoolean()).isTrue();
    assertThat(offered.get("discount").asString()).isEqualTo("2.50");

    JsonNode used =
        json(
            send(cashier, HttpMethod.PUT, rewards(order), Map.of("rewardId", id))
                .expectStatus()
                .isOk());
    JsonNode reward = used.get("totals").get("rewards").get(0);
    assertThat(reward.get("kind").asString()).isEqualTo("REWARD");
    assertThat(reward.get("name").asString()).isEqualTo("Free cola");
    assertThat(points()).isEqualTo(700);
    // Points in place of the reward.
    usePoints(order, 100).expectStatus().isOk();
    assertThat(points()).isEqualTo(900);
  }

  @Test
  void guestWithoutAccount_hasNoPoints() {
    String order = takeFour(newEmail());
    JsonNode offer = read(cashier, rewards(order));
    assertThat(offer.get("enabled").asBoolean()).isTrue();
    assertThat(offer.has("points")).isFalse();
    refused(usePoints(order, 100), 422, "LOYALTY_SIGN_IN_REQUIRED");
    for (Map<String, Object> invalid :
        List.<Map<String, Object>>of(
            Map.of(), Map.of("points", 0), Map.of("points", 100, "rewardId", UUID.randomUUID()))) {
      refused(send(cashier, HttpMethod.PUT, rewards(order), invalid), 400, "VALIDATION_FAILED");
    }
  }

  @Test
  void lastUseAndLastPoints_goToOneOfTwoTills() throws Exception {
    owner
        .post(
            "/api/v1/loyalty/members/%s/adjustments".formatted(guestId),
            Map.of("points", -900, "reason", "Used"))
        .expectStatus()
        .isOk();
    ApiSession other = onTill(pairTill("Patio"), STAFF_PIN);
    String code = coupon(1);
    String one = takeFour(guest);
    String two = takeFour(guest);

    assertThat(
            together(
                () -> status(send(cashier, HttpMethod.PUT, couponOf(one), Map.of("code", code))),
                () -> status(send(other, HttpMethod.PUT, couponOf(two), Map.of("code", code)))))
        .containsExactlyInAnyOrder(200, 422);
    assertThat(
            together(
                () -> status(send(cashier, HttpMethod.PUT, rewards(one), Map.of("points", 100))),
                () -> status(send(other, HttpMethod.PUT, rewards(two), Map.of("points", 100)))))
        .containsExactlyInAnyOrder(200, 422);
    assertThat(points()).isZero();
  }

  private static List<Integer> together(Callable<Integer> one, Callable<Integer> two)
      throws Exception {
    try (ExecutorService tills = Executors.newFixedThreadPool(2)) {
      List<Integer> answers = new ArrayList<>();
      for (Future<Integer> answer : tills.invokeAll(List.of(one, two))) {
        answers.add(answer.get());
      }
      return answers;
    }
  }

  private static int status(ResponseSpec response) {
    return response.expectBody().returnResult().getStatus().value();
  }

  private int points() {
    return schemaOwner
        .jdbc()
        .sql("select balance from loyalty_members where user_id = :user")
        .param("user", guestId)
        .query(Integer.class)
        .single();
  }

  /** A code for ten percent off from 5.00 on; what it is called. */
  private String coupon(int uses) {
    String code = "SAVE" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    owner
        .post(
            "/api/v1/coupons",
            Map.of(
                "code", code,
                "type", "PERCENTAGE",
                "percentOff", "10",
                "minimumOrder", "5.00",
                "maxUses", uses,
                "validFrom", "2026-01-01T00:00:00Z"))
        .expectStatus()
        .isCreated();
    return code;
  }

  private String takeCola() {
    String order = takeFour(null);
    change(order, 1).expectStatus().isOk();
    return order;
  }

  private String takeFour(String email) {
    Map<String, Object> more = new HashMap<>();
    more.put("lines", List.of(Map.of("itemId", menu.colaId(), "quantity", 4)));
    if (email != null) {
      more.put("guest", Map.of("name", "Asha", "email", email));
    }
    return json(takeOrder(cashier, more).expectStatus().isCreated()).get("id").asString();
  }

  private ResponseSpec change(String order, int quantity) {
    String line = order(manager, order).get("lines").get(0).get("lineId").asString();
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

  private ResponseSpec usePoints(String order, int points) {
    return send(cashier, HttpMethod.PUT, rewards(order), Map.of("points", points));
  }

  private ResponseSpec useCoupon(String order, String code) {
    return send(cashier, HttpMethod.PUT, couponOf(order), Map.of("code", code));
  }

  private static String rewards(String order) {
    return "/api/v1/orders/%s/rewards".formatted(order);
  }

  private static String couponOf(String order) {
    return "/api/v1/orders/%s/coupon".formatted(order);
  }

  private static ResponseSpec send(ApiSession by, HttpMethod method, String path, Object body) {
    return by.send(method, path, body, headers -> headers.set(HttpHeaders.IF_MATCH, "*"));
  }
}

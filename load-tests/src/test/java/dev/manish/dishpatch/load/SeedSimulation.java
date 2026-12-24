package dev.manish.dishpatch.load;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.atOnceUsers;
import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.core.CoreDsl.repeat;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.core.CoreDsl.slo;
import static io.gatling.javaapi.http.HttpDsl.header;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.ChainBuilder;
import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Session;
import io.gatling.javaapi.core.Simulation;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Creates the data the load test reads, through the public API as the owner: the workload's
 * locations, each open around the clock and taking cash pickup orders, with a menu of a few
 * categories and priced items, and a loyalty program at every location that every seeded customer
 * has joined. run.sh has already created the tenant, the owner and the customers, which the API has
 * no endpoint for. Every request must succeed, or the run stops before any load is applied.
 */
public final class SeedSimulation extends Simulation {

  private static final int CATEGORIES_PER_LOCATION = 6;
  private static final int ITEMS_PER_CATEGORY = 4;
  private static final String LOCATION_IDS_KEY = "locationIds";

  private static final String ALL_DAY_EVERY_DAY =
      """
      {"windows": [
        {"day": "MONDAY", "opensAt": "00:00:00", "closesAt": "23:59:00"},
        {"day": "TUESDAY", "opensAt": "00:00:00", "closesAt": "23:59:00"},
        {"day": "WEDNESDAY", "opensAt": "00:00:00", "closesAt": "23:59:00"},
        {"day": "THURSDAY", "opensAt": "00:00:00", "closesAt": "23:59:00"},
        {"day": "FRIDAY", "opensAt": "00:00:00", "closesAt": "23:59:00"},
        {"day": "SATURDAY", "opensAt": "00:00:00", "closesAt": "23:59:00"},
        {"day": "SUNDAY", "opensAt": "00:00:00", "closesAt": "23:59:00"}
      ]}\
      """;

  /**
   * Pickup only, cash at the counter accepted, no minimum order or fees. Every other location
   * accepts new orders by itself (the default since KAN-306); the rest wait for the staff screens
   * to accept them, so both paths carry load.
   */
  private static final String TAKES_CASH_PICKUP_ORDERS =
      """
      {"name": "Load test kitchen #{n}", "phone": "+12125550123",
       "timeZone": "America/New_York",
       "address": {"line1": "#{n} Main Street", "city": "New York", "region": "NY",
                   "postalCode": "10001", "countryCode": "US"},
       "acceptingOrders": true, "autoAcceptOrders": #{autoAccept},
       "acceptsPickup": true, "acceptsDelivery": false,
       "paymentMethods": {"online": false, "cashOnPickup": true, "cashOnDelivery": false},
       "taxRate": "0.08875", "restaurantFee": "0.00", "deliveryFee": "0.00",
       "minOrderAmount": "0.00", "preparationMinutes": 20, "lastOrderBufferMinutes": 0,
       "sendOrderEmails": false, "tips": {"enabled": false, "percentages": [15, 18, 20]},
       "socialLinks": {}}\
      """;

  /** Two points a dollar, 100 points pay 5.00, no tiers or expiry. */
  private static final String LOYALTY_PROGRAM =
      """
      {"enabled": true, "pointsPerDollar": "2.00", "pointsDiscountEnabled": true,
       "redeemPoints": 100, "redeemValue": "5.00", "minRedeemPoints": 100,
       "maxRedeemPercent": 50, "signupBonus": 0, "tiersEnabled": false, "tierWindowMonths": 12,
       "expiryEnabled": false, "expiryMonths": 12, "locationIds": %s}\
      """;

  /** Sets up the single seeding user. */
  public SeedSimulation() {
    Workload workload = Workload.fromSystemProperties();
    String bearer = Requests.BEARER;

    ChainBuilder menu =
        repeat(CATEGORIES_PER_LOCATION, "c")
            .on(
                http("create menu category")
                    .post("/api/v1/menu/categories")
                    .header("Authorization", bearer)
                    .body(
                        StringBody(
                            """
                            {"name": "Category #{c}", "locationId": "#{locationId}"}\
                            """))
                    .check(status().is(201), jsonPath("$.id").saveAs("categoryId")),
                repeat(ITEMS_PER_CATEGORY, "i")
                    .on(
                        http("create menu item")
                            .post("/api/v1/menu/items")
                            .header("Authorization", bearer)
                            .body(
                                StringBody(
                                    """
                                    {"name": "Dish #{c}-#{i}", "price": "1#{i}.50",
                                     "categoryId": "#{categoryId}", "locationId": "#{locationId}"}\
                                    """))
                            .check(status().is(201))));

    ScenarioBuilder seed =
        scenario("Seed locations, menus and the loyalty program")
            .exec(Requests.signIn(workload))
            .exec(session -> session.set(LOCATION_IDS_KEY, new ArrayList<String>()))
            .exec(
                repeat(workload.locations(), "n")
                    .on(
                        http("create location")
                            .post("/api/v1/admin/locations")
                            .header("Authorization", bearer)
                            .body(
                                StringBody(
                                    """
                                    {"name": "Load test kitchen #{n}", "slug": "load-#{n}",
                                     "orderPrefix": "L#{n}-", "phone": "+12125550123",
                                     "currency": "USD", "timeZone": "America/New_York",
                                     "address": {"line1": "#{n} Main Street", "city": "New York",
                                                 "region": "NY", "postalCode": "10001",
                                                 "countryCode": "US"}}\
                                    """))
                            .check(
                                status().is(201),
                                jsonPath("$.id").saveAs("locationId"),
                                header("ETag").saveAs("etag")),
                        exec(SeedSimulation::rememberLocation),
                        exec(session -> session.set("autoAccept", session.getInt("n") % 2 == 0)),
                        http("take cash pickup orders")
                            .put("/api/v1/admin/locations/#{locationId}")
                            .header("Authorization", bearer)
                            .header("If-Match", "#{etag}")
                            .body(StringBody(TAKES_CASH_PICKUP_ORDERS))
                            .check(status().is(200), header("ETag").saveAs("etag")),
                        http("set opening hours")
                            .put("/api/v1/admin/locations/#{locationId}/hours")
                            .header("Authorization", bearer)
                            .header("If-Match", "#{etag}")
                            .body(StringBody(ALL_DAY_EVERY_DAY))
                            .check(status().is(200)),
                        menu))
            .exec(
                http("read loyalty settings")
                    .get("/api/v1/loyalty/settings")
                    .header("Authorization", bearer)
                    .check(status().is(200), header("ETag").saveAs("loyaltyEtag")))
            .exec(
                http("start loyalty program")
                    .put("/api/v1/loyalty/settings")
                    .header("Authorization", bearer)
                    .header("If-Match", "#{loyaltyEtag}")
                    .body(
                        StringBody(session -> LOYALTY_PROGRAM.formatted(locationIdsJson(session))))
                    .check(status().is(200)))
            .exec(
                repeat(workload.customers(), "k")
                    .on(
                        Requests.signInAsCustomer(workload, "k"),
                        exec(
                            http("join loyalty program")
                                .post("/api/v1/loyalty/me/join")
                                .header("Authorization", bearer)
                                .check(status().is(200)))));

    setUp(seed.injectOpen(atOnceUsers(1)))
        .protocols(Requests.protocol(workload))
        .slos(slo.requests().errorCount().is(0));
  }

  private static Session rememberLocation(Session session) {
    List<String> ids = new ArrayList<>(session.getList(LOCATION_IDS_KEY));
    ids.add(session.getString("locationId"));
    return session.set(LOCATION_IDS_KEY, ids);
  }

  private static String locationIdsJson(Session session) {
    List<String> ids = session.getList(LOCATION_IDS_KEY);
    return ids.stream().map("\"%s\""::formatted).collect(Collectors.joining(", ", "[", "]"));
  }
}

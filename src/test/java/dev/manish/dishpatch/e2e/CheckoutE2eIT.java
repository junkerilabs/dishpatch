package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.notContaining;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.location.domain.GeocodedAddress;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationSettings;
import dev.manish.dishpatch.location.domain.LocationSettings.ScheduledOrders;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.GeocodedAddressRepository;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Placing orders over real HTTP (KAN-193): a guest's order is placed once whatever the retries, a
 * signed-in customer's shows in their order list, and staff, missing keys and wrong details are
 * refused. Each order pays the online fees its location's fee payer gives it (KAN-230), shown as
 * their own lines, and a guest pays by card on the restaurant's account with the token they get
 * when placing the order (KAN-229). A cash order is accepted as it is placed, unless its location
 * leaves orders to staff (KAN-306).
 */
@TestPropertySource(properties = "dishpatch.location.maps.server-key=test-server-key")
class CheckoutE2eIT extends ApiE2eTest {

  private static final Duration WEBHOOK_WAIT = Duration.ofSeconds(60);

  /** A location's editable details, as its settings page sends them, taking cash for pickup. */
  static final Map<String, Object> LOCATION_DETAILS =
      Map.ofEntries(
          Map.entry("name", "Side Street"),
          Map.entry(
              "address",
              Map.of(
                  "line1", "2 Side St",
                  "city", "New York",
                  "region", "NY",
                  "postalCode", "10001",
                  "countryCode", "US")),
          Map.entry("phone", "+12125550124"),
          Map.entry("timeZone", "America/New_York"),
          Map.entry("taxRate", "0.08"),
          Map.entry("restaurantFee", "1.00"),
          Map.entry("deliveryFee", "4.00"),
          Map.entry("minOrderAmount", "0.00"),
          Map.entry("preparationMinutes", 30),
          Map.entry("lastOrderBufferMinutes", 0),
          Map.entry("acceptsPickup", true),
          Map.entry("acceptsDelivery", true),
          Map.entry("acceptingOrders", true),
          Map.entry(
              "paymentMethods",
              Map.of("online", true, "cashOnDelivery", false, "cashOnPickup", true)),
          Map.entry("tips", Map.of("enabled", true, "percentages", List.of(15, 20))),
          Map.entry("socialLinks", Map.of()),
          Map.entry("sendOrderEmails", true));

  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private TransactionTemplate transactions;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private WireMockServer stripeApi;
  @Autowired private GeocodedAddressRepository geocodes;
  @Autowired private DataSource dataSource;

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
              location = locations.save(openLocation()).getId();
              menu = OrderMenu.save(categories, items, groups);
              return null;
            }));
    stripeAccounts.connect(tenant, location, true);
  }

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void guest_placesOneOrder_whateverTheRetries() {
    String email = TestData.email();
    Map<String, Object> body = guestOrder(email);
    ApiSession guest = browser(tenant);

    byte[] first =
        place(guest, "retry-1", body)
            .expectStatus()
            .isCreated()
            .expectHeader()
            .doesNotExist(IdempotentResponse.REPLAYED_HEADER)
            .expectBody()
            .jsonPath("$.orderNumber")
            .isEqualTo("MS-1")
            .jsonPath("$.status")
            .isEqualTo("PENDING")
            .jsonPath("$.channel")
            .isEqualTo("WEBSITE")
            .jsonPath("$.guest.email")
            .isEqualTo(email)
            .jsonPath("$.lines.length()")
            .isEqualTo(2)
            // 26.62 for the food, tax, restaurant fee and tip, and the $1.00 Dishpatch fee new
            // locations pass to the customer.
            .jsonPath("$.totals.total")
            .isEqualTo("27.62")
            .returnResult()
            .getResponseBody();
    String id = JsonMapper.shared().readTree(first).get("id").asString();

    place(guest, "retry-1", body)
        .expectStatus()
        .isCreated()
        .expectHeader()
        .valueEquals(IdempotentResponse.REPLAYED_HEADER, "true")
        .expectBody()
        .jsonPath("$.id")
        .isEqualTo(id);
    Map<String, Object> pretending = new HashMap<>(body);
    pretending.put("channel", "TILL");
    place(guest, "retry-3", pretending).expectStatus().isBadRequest();
    Map<String, Object> changed = new HashMap<>(body);
    changed.put("tip", "5.00");
    place(guest, "retry-1", changed)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("IDEMPOTENCY_KEY_REUSED");
    place(guest, "retry-2", body)
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.orderNumber")
        .isEqualTo("MS-2");
  }

  @Test
  void guest_zeroDiscountCoupon_isRefusedAndSpendsNoUse() {
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    String couponId =
        JsonMapper.shared()
            .readTree(
                owner
                    .post(
                        "/api/v1/coupons",
                        Map.of(
                            "code", "SPEND100",
                            "type", "SPEND_X_GET_Y",
                            "amountOff", "5.00",
                            "minimumSpend", "100.00",
                            "maxUses", 1,
                            "validFrom", "2026-01-01T00:00:00Z"))
                    .expectStatus()
                    .isCreated()
                    .expectBody()
                    .returnResult()
                    .getResponseBody())
            .get("id")
            .asString();

    Map<String, Object> body = new HashMap<>(guestOrder(TestData.email()));
    body.put("couponCode", "SPEND100");
    place(browser(tenant), "zero-coupon-1", body)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("COUPON_NO_DISCOUNT");
    owner
        .get("/api/v1/coupons/" + couponId)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.usesCount")
        .isEqualTo(0);
  }

  @Test
  void aQuote_isWhatTheOrderThenCosts_forPickupAndDelivery_andSpendsNoCouponUse() {
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    owner
        .post(
            "/api/v1/coupons",
            Map.of(
                "code", "TAKE2",
                "type", "FIXED_AMOUNT",
                "amountOff", "2.00",
                "maxUses", 1,
                "validFrom", "2026-01-01T00:00:00Z"))
        .expectStatus()
        .isCreated();
    ApiSession guest = browser(tenant);
    Map<String, Object> pickup = new HashMap<>(guestOrder(TestData.email()));
    pickup.put("couponCode", "TAKE2");
    // A guest sees the price before giving their details.
    Map<String, Object> anonymous = new HashMap<>(pickup);
    anonymous.remove("guest");

    quote(guest, anonymous);
    JsonNode quoted = quote(guest, anonymous);
    // 21.50 less 2.00; tax 8% of 19.50; fees 1.00 and 1.00; tip 2.40.
    assertThat(quoted.get("currency").asString()).isEqualTo("USD");
    assertThat(quoted.get("discount").asString()).isEqualTo("2.00");
    assertThat(quoted.get("tax").asString()).isEqualTo("1.56");
    assertThat(quoted.get("total").asString()).isEqualTo("25.46");
    assertThat(quoted.has("creditCardSurcharge")).isFalse();
    // The coupon's only use is still there for the order.
    assertSamePrice(quoted, place(guest, "quoted-1", pickup));
    guest
        .post(quotesPath(), anonymous)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("COUPON_NOT_VALID");

    owner
        .post(
            "/api/v1/admin/locations/%s/delivery-zones".formatted(location),
            Map.of(
                "name",
                "Downtown",
                "kind",
                "AREA",
                "deliveryFee",
                "2.50",
                "boundary",
                List.of(
                    Map.of("latitude", 40.69, "longitude", -74.01),
                    Map.of("latitude", 40.69, "longitude", -73.99),
                    Map.of("latitude", 40.71, "longitude", -73.99),
                    Map.of("latitude", 40.71, "longitude", -74.01))))
        .expectStatus()
        .isCreated();
    Map<String, Object> delivery = new HashMap<>(guestOrder(TestData.email()));
    delivery.put("fulfillment", "DELIVERY");
    known("5 Elm St", 40.7, -74.0);
    delivery.put("delivery", Map.of("address", address("5 Elm St")));
    JsonNode delivered = quote(guest, delivery);
    assertThat(delivered.get("deliveryFee").asString()).isEqualTo("2.50");
    assertSamePrice(delivered, place(guest, "quoted-2", delivery));

    // A point beside the address changes nothing: the driver goes to the address (KAN-328).
    known("90 Far Rd", 40.9, -74.0);
    Map<String, Object> elsewhere = new HashMap<>(delivery);
    elsewhere.put(
        "delivery", Map.of("address", address("90 Far Rd"), "latitude", 40.7, "longitude", -74.0));
    guest
        .post(quotesPath(), elsewhere)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("OUTSIDE_DELIVERY_ZONES");
    place(guest, "far-1", elsewhere)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("OUTSIDE_DELIVERY_ZONES");
    elsewhere.put(
        "delivery", Map.of("address", address("5 Elm St"), "latitude", 40.9, "longitude", -74.0));
    assertSamePrice(quote(guest, elsewhere), place(guest, "near-1", elsewhere));
  }

  private static Map<String, String> address(String line1) {
    return Map.of(
        "line1", line1,
        "city", "New York",
        "region", "NY",
        "postalCode", "10002",
        "countryCode", "US");
  }

  /** Stores where Google said an address is, so the test makes no call. */
  private void known(String line1, double latitude, double longitude) {
    String line = new PostalAddress(line1, null, "New York", "NY", "10002", "US").singleLine();
    TwoTenants.as(
        tenant,
        () ->
            geocodes.saveAndFlush(
                new GeocodedAddress(
                    line.toLowerCase(Locale.ROOT),
                    Optional.of(new Coordinates(latitude, longitude)),
                    Instant.now())));
  }

  /** The coupon's only use comes back with a cancelled order, and stays with a sold one. */
  @Test
  void couponUse_comesBackWhenAnUnpaidOrCashOrderIsCancelled_andStaysOnceItIsPickedUp() {
    changeLocation(CheckoutE2eIT::takeCash);
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    final String couponId = singleUseCoupon(owner, "ONCE");
    ApiSession guest = browser(tenant);
    Map<String, Object> online = new HashMap<>(guestOrder(TestData.email()));
    online.put("couponCode", "ONCE");
    Map<String, Object> cash = new HashMap<>(cashOrder());
    cash.put("couponCode", "ONCE");

    String unpaid = placedId(place(guest, "once-1", online));
    place(guest, "once-2", cash)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("COUPON_NOT_VALID");
    move(owner, unpaid, "CANCELLED").expectStatus().isOk();
    move(owner, unpaid, "CANCELLED").expectStatus().isEqualTo(422);
    String cancelled = placedId(place(guest, "once-3", cash));
    move(owner, cancelled, "CANCELLED").expectStatus().isOk();
    String sold = placedId(place(guest, "once-4", cash));
    for (String status : List.of("PREPARING", "READY_FOR_PICKUP", "PICKED_UP")) {
      move(owner, sold, status).expectStatus().isOk();
    }

    place(guest, "once-5", cash).expectStatus().isEqualTo(422);
    owner
        .get("/api/v1/coupons/%s/stats".formatted(couponId))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.used")
        .isEqualTo(1);
  }

  private static ResponseSpec move(ApiSession owner, String order, String status) {
    return owner.send(
        HttpMethod.PATCH,
        "/api/v1/orders/%s/status".formatted(order),
        Map.of("status", status),
        headers ->
            headers.set(
                HttpHeaders.IF_MATCH,
                owner
                    .get("/api/v1/orders/%s".formatted(order))
                    .returnResult(byte[].class)
                    .getResponseHeaders()
                    .getETag()));
  }

  private static String placedId(ResponseSpec placed) {
    return JsonMapper.shared()
        .readTree(placed.expectStatus().isCreated().expectBody().returnResult().getResponseBody())
        .get("id")
        .asString();
  }

  private static String singleUseCoupon(ApiSession owner, String code) {
    return placedId(
        owner.post(
            "/api/v1/coupons",
            Map.of(
                "code", code,
                "type", "FIXED_AMOUNT",
                "amountOff", "2.00",
                "maxUses", 1,
                "validFrom", "2026-01-01T00:00:00Z")));
  }

  @Test
  void quotes_areRefusedAsTheOrderWouldBe_andOnlyForGuestsAndCustomers() {
    Map<String, Object> order = guestOrder(TestData.email());
    Map<String, Object> cash = new HashMap<>(order);
    cash.put("paymentMethod", "CASH_ON_PICKUP");
    browser(tenant)
        .post(quotesPath(), cash)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PAYMENT_METHOD_NOT_ACCEPTED");
    Map<String, Object> forHere = new HashMap<>(order);
    forHere.put("fulfillment", "FOR_HERE");
    browser(tenant)
        .post(quotesPath(), forHere)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("FOR_HERE_NOT_OFFERED");
    place(browser(tenant), "for-here-1", forHere)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("FOR_HERE_NOT_OFFERED");
    Map<String, Object> unknownCode = new HashMap<>(order);
    unknownCode.put("couponCode", "NOSUCHCODE");
    browser(tenant)
        .post(quotesPath(), unknownCode)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("COUPON_NOT_FOUND");
    // A code that depends on who the guest is says so at once, before they type an email.
    Map<String, Object> firstOrderCode = new HashMap<>(order);
    firstOrderCode.remove("guest");
    firstOrderCode.put("couponCode", firstOrderCoupon());
    browser(tenant)
        .post(quotesPath(), firstOrderCode)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("COUPON_SIGN_IN_REQUIRED");
    browser(newTenant()).post(quotesPath(), order).expectStatus().isNotFound();
    String email = newEmail();
    saveUser(tenant, email, Role.STAFF);
    ApiSession staff = browser(tenant);
    staff.signIn(email, PASSWORD);
    staff.post(quotesPath(), order).expectStatus().isForbidden();
  }

  private String firstOrderCoupon() {
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    owner
        .post(
            "/api/v1/coupons",
            Map.of(
                "code", "FIRST5",
                "type", "FIXED_AMOUNT",
                "amountOff", "5.00",
                "firstOrderOnly", true,
                "validFrom", "2026-01-01T00:00:00Z"))
        .expectStatus()
        .isCreated();
    return "FIRST5";
  }

  private JsonNode quote(ApiSession session, Map<String, Object> body) {
    return JsonMapper.shared()
        .readTree(
            session
                .post(quotesPath(), body)
                .expectStatus()
                .isOk()
                .expectBody()
                .returnResult()
                .getResponseBody());
  }

  private String quotesPath() {
    return "/api/v1/locations/%s/order-quotes".formatted(location);
  }

  @Test
  void tipTooLargeOrWithAnExponent_isRefusedBeforePricing() {
    for (String tip : List.of("1E+500000000", "100000.00", "1.00000000001")) {
      Map<String, Object> body = new HashMap<>(guestOrder(newEmail()));
      body.put("tip", tip);

      browser(tenant).post(quotesPath(), body).expectStatus().isBadRequest();
      browser(tenant).post(path(location), body).expectStatus().isBadRequest();
    }
  }

  /** Every amount of the quote is the placed order's amount of the same name. */
  private static void assertSamePrice(JsonNode quote, ResponseSpec placed) {
    JsonNode totals =
        JsonMapper.shared()
            .readTree(
                placed.expectStatus().isCreated().expectBody().returnResult().getResponseBody())
            .get("totals");
    for (Map.Entry<String, JsonNode> amount : quote.properties()) {
      assertThat(totals.get(amount.getKey())).as(amount.getKey()).isEqualTo(amount.getValue());
    }
  }

  @Test
  void customer_placesOrder_andFindsItInTheirList() {
    String email = newEmail();
    saveUser(tenant, email, Role.CUSTOMER);
    ApiSession customer = browser(tenant);
    customer.signIn(email, PASSWORD);
    Map<String, Object> body = new HashMap<>(guestOrder(email));
    body.remove("guest");

    String id =
        JsonMapper.shared()
            .readTree(
                place(customer, "cust-1", body)
                    .expectStatus()
                    .isCreated()
                    .expectBody()
                    .returnResult()
                    .getResponseBody())
            .get("id")
            .asString();

    JsonNode list =
        JsonMapper.shared()
            .readTree(
                customer
                    .get("/api/v1/orders")
                    .expectStatus()
                    .isOk()
                    .expectBody()
                    .returnResult()
                    .getResponseBody());
    assertThat(list.get("orders").get(0).get("id").asString()).isEqualTo(id);
    place(customer, "cust-2", guestOrder(email))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("GUEST_DETAILS_INVALID");
  }

  @Test
  void staff_missingKeys_missingGuestDetails_andUntakenPaymentMethods_areRefused() {
    String email = newEmail();
    saveUser(tenant, email, Role.MANAGER);
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);
    ApiSession guest = browser(tenant);
    String guestEmail = TestData.email();

    place(manager, "staff-1", guestOrder(guestEmail)).expectStatus().isForbidden();
    guest
        .post(path(), guestOrder(guestEmail))
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("IDEMPOTENCY_KEY_INVALID");
    Map<String, Object> anonymous = new HashMap<>(guestOrder(guestEmail));
    anonymous.remove("guest");
    place(guest, "anon-1", anonymous)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("GUEST_DETAILS_INVALID");
    Map<String, Object> cash = new HashMap<>(guestOrder(guestEmail));
    cash.put("paymentMethod", "CASH_ON_PICKUP");
    place(guest, "cash-1", cash)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PAYMENT_METHOD_NOT_ACCEPTED");
    place(browser(newTenant()), "other-1", guestOrder(guestEmail)).expectStatus().isNotFound();
  }

  @Test
  void onlineOrders_showTheRestaurantFeeAndTheServiceFee_asTheirOwnLines_onEachOption() {
    ApiSession guest = browser(tenant);
    // Option 2, the default: the customer pays the $1.00 Dishpatch fee as the service fee.
    place(guest, "fee-1", guestOrder(TestData.email()))
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.totals.restaurantFee")
        .isEqualTo("1.00")
        .jsonPath("$.totals.serviceFee")
        .isEqualTo("1.00")
        .jsonPath("$.totals.creditCardSurcharge")
        .isEqualTo("0.00")
        .jsonPath("$.totals.total")
        .isEqualTo("27.62");

    changeLocation(location -> location.changeFeePayer(FeePayer.RESTAURANT));
    place(guest, "fee-2", guestOrder(TestData.email()))
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.totals.restaurantFee")
        .isEqualTo("1.00")
        .jsonPath("$.totals.serviceFee")
        .isEqualTo("0.00")
        .jsonPath("$.totals.total")
        .isEqualTo("26.62");

    // Option 3: the service fee stays the Dishpatch fee, and the credit card surcharge is its own
    // line. Checkout can't know the card's funding yet, so the line is zero until the payment adds
    // it for a credit card (KAN-238).
    changeLocation(
        location -> location.changeFeePayer(FeePayer.CUSTOMER_SERVICE_FEE_AND_SURCHARGE));
    place(guest, "fee-3", guestOrder(TestData.email()))
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.totals.serviceFee")
        .isEqualTo("1.00")
        .jsonPath("$.totals.creditCardSurcharge")
        .isEqualTo("0.00")
        .jsonPath("$.totals.total")
        .isEqualTo("27.62");
  }

  @Test
  void aLocationWithNoRestaurantFee_showsOnlyTheServiceFee() {
    changeLocation(location -> location.changeOrderingRules(rules(new BigDecimal("0.00"))));

    place(browser(tenant), "no-fee-1", guestOrder(TestData.email()))
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.totals.restaurantFee")
        .isEqualTo("0.00")
        .jsonPath("$.totals.serviceFee")
        .isEqualTo("1.00")
        .jsonPath("$.totals.total")
        .isEqualTo("26.62");
  }

  @Test
  void onlineTotals_tooSmallForCard_areRefused_whileOnesPaidInFullByCouponGoToTheKitchen() {
    changeLocation(location -> {
      location.changeOrderingRules(rules(new BigDecimal("0.00")));
      location.changeFeePayer(FeePayer.RESTAURANT);
    });
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    // A cola is 2.50, so these leave 0.43 with tax, and nothing.
    coupon(owner, "NEARLY", "2.10");
    coupon(owner, "ALL", "2.50");
    ApiSession guest = browser(tenant);

    guest.post(quotesPath(), cola("NEARLY")).expectStatus().isEqualTo(422);
    place(guest, "tiny-1", cola("NEARLY"))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("ORDER_BELOW_CARD_MINIMUM");
    String id =
        JsonMapper.shared()
            .readTree(
                place(guest, "free-1", cola("ALL"))
                    .expectStatus()
                    .isCreated()
                    .expectBody()
                    .jsonPath("$.totals.total")
                    .isEqualTo("0.00")
                    .jsonPath("$.status")
                    .isEqualTo("CONFIRMED")
                    .returnResult()
                    .getResponseBody())
            .get("id")
            .asString();
    // Nothing was charged, so cancelling it asks Stripe for nothing.
    owner
        .send(
            HttpMethod.PATCH,
            "/api/v1/orders/%s/status".formatted(id),
            Map.of("status", "CANCELLED"),
            headers ->
                headers.set(
                    HttpHeaders.IF_MATCH,
                    owner
                        .get("/api/v1/orders/%s".formatted(id))
                        .returnResult(byte[].class)
                        .getResponseHeaders()
                        .getETag()))
        .expectStatus()
        .isOk();
    assertThat(stripeApi.getAllServeEvents()).isEmpty();
  }

  private static void coupon(ApiSession owner, String code, String amountOff) {
    owner
        .post(
            "/api/v1/coupons",
            Map.of(
                "code",
                code,
                "type",
                "FIXED_AMOUNT",
                "amountOff",
                amountOff,
                "validFrom",
                "2026-01-01T00:00:00Z"))
        .expectStatus()
        .isCreated();
  }

  /** One cola for pickup, paid online with a coupon and no tip. */
  private Map<String, Object> cola(String coupon) {
    Map<String, Object> order = new HashMap<>(guestOrder(TestData.email()));
    order.put("tip", "0.00");
    order.put("couponCode", coupon);
    order.put("lines", List.of(Map.of("itemId", menu.colaId(), "quantity", 1)));
    return order;
  }

  @Test
  void cashOrders_payNoOnlineFee() {
    changeLocation(location ->
        location.changeSettings(
            new LocationSettings(
                new LocationSettings.PaymentMethods(true, false, true), null, null, true, null)));
    Map<String, Object> cash = new HashMap<>(guestOrder(TestData.email()));
    cash.put("paymentMethod", "CASH_ON_PICKUP");

    place(browser(tenant), "cash-fee-1", cash)
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.totals.serviceFee")
        .isEqualTo("0.00")
        .jsonPath("$.totals.total")
        .isEqualTo("26.62");
  }

  @Test
  void aLocationThatNeverTouchedTheSetting_acceptsCashOrdersWhenTheyArePlaced() {
    changeLocation(CheckoutE2eIT::takeCash);
    Map<String, Object> cash = cashOrder();

    for (int attempt = 0; attempt < 2; attempt++) {
      // The retry reads the same accepted order; it is not accepted again (KAN-306).
      place(browser(tenant), "auto-1", cash)
          .expectStatus()
          .isCreated()
          .expectHeader()
          .valueEquals(HttpHeaders.ETAG, "\"1\"")
          .expectBody()
          .jsonPath("$.status")
          .isEqualTo("CONFIRMED")
          .jsonPath("$.history.length()")
          .isEqualTo(2)
          .jsonPath("$.history[-1].to")
          .isEqualTo("CONFIRMED");
    }
  }

  @Test
  void aLargeCashOrder_waitsForStaff_andOneOfTooManyUnitsIsRefused() {
    changeLocation(CheckoutE2eIT::takeCash);
    Map<String, Object> large = cashOrder();
    Map<String, Object> line = Map.of("itemId", menu.colaId(), "quantity", 50);
    large.put("lines", Collections.nCopies(2, line));

    ApiSession guest = browser(tenant);
    place(guest, "large-1", large)
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("PENDING");

    large.put("lines", Collections.nCopies(11, line));
    place(guest, "large-2", large)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("TOO_MANY_UNITS")
        .jsonPath("$.maxUnits")
        .isEqualTo(500);
  }

  @Test
  void anOrderAtAnotherTotalThanShown_isRefusedWithTheTotal_andPlacedOnceItIsAgreedTo() {
    changeLocation(CheckoutE2eIT::takeCash);
    ApiSession guest = browser(tenant);
    Map<String, Object> order = cashOrder();
    order.put("expectedTotal", "0.01");

    JsonNode refusal = json(place(guest, "shown-1", order).expectStatus().isEqualTo(409));
    assertThat(refusal.get("code").asString()).isEqualTo("ORDER_TOTAL_CHANGED");
    order.put("expectedTotal", refusal.get("total").get("amount").asString());

    // The refused request left nothing behind, so the same key places the order.
    place(guest, "shown-1", order).expectStatus().isCreated();
    order.put("tip", "1000.00");
    place(guest, "shown-2", order)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("TIP_TOO_HIGH");
  }

  @Test
  void aLocationThatTurnsAutoAcceptOff_leavesNewOrdersToStaff_whileAnotherAcceptsItsOwn() {
    changeLocation(CheckoutE2eIT::takeCash);
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    UUID manual =
        TwoTenants.as(
            tenant,
            () ->
                transactions.execute(status -> {
                  Location second = openLocation("side-street");
                  takeCash(second);
                  return locations.save(second).getId();
                }));
    setAutoAccept(owner, manual, false);

    final String waiting = placedStatus(manual, "manual-1", "PENDING");
    placedStatus(location, "auto-2", "CONFIRMED");

    // Turning it on again accepts new orders only; the waiting one is still the staff's.
    setAutoAccept(owner, manual, true);
    placedStatus(manual, "manual-2", "CONFIRMED");
    String order = "/api/v1/orders/%s".formatted(waiting);
    owner.get(order).expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("PENDING");
    owner
        .send(
            HttpMethod.PATCH,
            "%s/status".formatted(order),
            Map.of("status", "CONFIRMED"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("CONFIRMED");
  }

  /** Places a cash order at a location, checks the status it starts with and returns its id. */
  private String placedStatus(UUID at, String key, String status) {
    return JsonMapper.shared()
        .readTree(
            place(browser(tenant), at, key, cashOrder())
                .expectStatus()
                .isCreated()
                .expectBody()
                .jsonPath("$.status")
                .isEqualTo(status)
                .returnResult()
                .getResponseBody())
        .get("id")
        .asString();
  }

  /** Changes the setting as the owner does: the whole location is read, edited and sent back. */
  private static void setAutoAccept(ApiSession owner, UUID location, boolean automatic) {
    String path = "/api/v1/admin/locations/%s".formatted(location);
    var read =
        owner
            .get(path)
            .expectStatus()
            .isOk()
            .expectBody()
            .jsonPath("$.autoAcceptOrders")
            .isEqualTo(!automatic)
            .returnResult();
    Map<String, Object> details = new HashMap<>(LOCATION_DETAILS);
    details.put("autoAcceptOrders", automatic);
    owner
        .send(
            HttpMethod.PUT,
            path,
            details,
            headers -> headers.set(HttpHeaders.IF_MATCH, read.getResponseHeaders().getETag()))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.autoAcceptOrders")
        .isEqualTo(automatic);
  }

  static void takeCash(Location location) {
    location.changeSettings(
        new LocationSettings(
            new LocationSettings.PaymentMethods(true, false, true),
            null,
            null,
            true,
            ScheduledOrders.OFF));
  }

  private Map<String, Object> cashOrder() {
    Map<String, Object> cash = new HashMap<>(guestOrder(TestData.email()));
    cash.put("paymentMethod", "CASH_ON_PICKUP");
    return cash;
  }

  private void changeLocation(Consumer<Location> change) {
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              Location saved = locations.findById(location).orElseThrow();
              change.accept(saved);
              return locations.save(saved);
            }));
  }

  @Test
  void freeText_isKeptAsTyped_butNullBytesAndControlCharactersAreRefused() {
    ApiSession guest = browser(tenant);
    String email = TestData.email();
    Map<String, Object> typed = new HashMap<>(guestOrder(email));
    typed.put("specialInstructions", "<no onions>\nRing twice");

    place(guest, "text-1", typed)
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.specialInstructions")
        .isEqualTo("<no onions>\nRing twice");
    Map<String, Object> nullByte = new HashMap<>(guestOrder(email));
    nullByte.put("specialInstructions", "No onions\u0000");
    place(guest, "text-2", nullByte).expectStatus().isBadRequest();
    Map<String, Object> escape = new HashMap<>(guestOrder(email));
    escape.put(
        "guest",
        Map.of(
            "name",
            "%s\u001b[2J".formatted(TestData.fullName()),
            "email",
            email,
            "phone",
            "+12125550123"));
    place(guest, "text-3", escape).expectStatus().isBadRequest();
  }

  @Test
  void guest_paysByCardOnTheRestaurantsAccount_withTheTokenFromPlacingTheOrder() {
    JsonNode placed =
        JsonMapper.shared()
            .readTree(
                place(browser(tenant), "pay-1", guestOrder(TestData.email()))
                    .expectStatus()
                    .isCreated()
                    .expectBody()
                    .returnResult()
                    .getResponseBody());
    // The lines the checkout page shows before the pay button (KAN-229).
    JsonNode totals = placed.get("totals");
    assertThat(totals.get("restaurantFee").asString()).isEqualTo("1.00");
    assertThat(totals.get("serviceFee").asString()).isEqualTo("1.00");
    assertThat(totals.get("creditCardSurcharge").asString()).isEqualTo("0.00");
    assertThat(totals.get("total").asString()).isEqualTo("27.62");
    String token = placed.get("guestToken").asString();
    String intentId = "pi_%s".formatted(TestData.hex(24));
    stubIntent(intentId, 2762);

    ApiSession guest = browser(tenant);
    for (int ask = 0; ask < 2; ask++) {
      guest
          .post(guestPaymentPath(token), Map.of())
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.clientSecret")
          .isEqualTo("%s_secret_e2e".formatted(intentId))
          .jsonPath("$.publishableKey")
          .isEqualTo(StripeStub.PUBLISHABLE_KEY)
          .jsonPath("$.stripeAccount")
          .isEqualTo(StripeStub.accountId(location))
          .jsonPath("$.amount")
          .isEqualTo("27.62");
    }
    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/payment_intents"))
            .withHeader("Stripe-Account", equalTo(StripeStub.accountId(location)))
            .withRequestBody(containing("amount=2762")));
  }

  /**
   * The restaurant's app keeps no cookies, so no request of it has a CSRF token (KAN-413). The
   * order says it came from the app, for the guest and for the staff.
   */
  @Test
  void guestInTheApp_checksQuotesOrdersAndPays_withoutAnyCookie() {
    Map<String, Object> order = guestOrder(TestData.email());
    app("/api/v1/locations/%s/delivery-check".formatted(location), Map.of("postalCode", "10001"))
        .expectStatus()
        .value(status -> assertThat(status).isNotEqualTo(403));
    app("/api/v1/locations/%s/order-quotes".formatted(location), order)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.total")
        .isEqualTo("27.62");

    // Nothing in the body can say where an order comes from.
    Map<String, Object> pretending = new HashMap<>(order);
    pretending.put("channel", "TILL");
    app(path(), pretending).expectStatus().isBadRequest();
    JsonNode placed = json(app(path(), order).expectStatus().isCreated());

    assertThat(placed.get("channel").asString()).isEqualTo("APP");
    String intentId = "pi_%s".formatted(TestData.hex(24));
    stubIntent(intentId, 2762);
    app(guestPaymentPath(placed.get("guestToken").asString()), Map.of())
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.clientSecret")
        .isEqualTo("%s_secret_e2e".formatted(intentId));
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    owner
        .get("/api/v1/orders/%s".formatted(placed.get("id").asString()))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.channel")
        .isEqualTo("APP");
    owner
        .get("/api/v1/orders?channel=APP")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.orders.length()")
        .isEqualTo(1);
  }

  @Test
  void customerSignedInToTheApp_placesAnAppOrder() {
    String email = newEmail();
    saveUser(tenant, email, Role.CUSTOMER);
    String token =
        json(app("/api/v1/auth/app/login", Map.of("email", email, "password", PASSWORD)))
            .get("accessToken")
            .asString();
    Map<String, Object> order = new HashMap<>(guestOrder(email));
    order.remove("guest");

    JsonNode placed =
        json(
            app(path(), order, headers -> headers.setBearerAuth(token)).expectStatus().isCreated());

    assertThat(placed.get("channel").asString()).isEqualTo("APP");
  }

  /** A request as an app sends it: no cookie, no CSRF token, and nothing that a browser adds. */
  private ResponseSpec app(String uri, Map<String, Object> body) {
    return app(uri, body, headers -> {});
  }

  private ResponseSpec app(String uri, Map<String, Object> body, Consumer<HttpHeaders> headers) {
    return client
        .post()
        .uri(uri)
        .header("X-Tenant", tenant.getSlug())
        .header(IdempotentRequest.HEADER, TestData.hex(16))
        .headers(headers)
        .contentType(MediaType.APPLICATION_JSON)
        .body(body)
        .exchange();
  }

  private static JsonNode json(ResponseSpec response) {
    return JsonMapper.shared().readTree(response.expectBody().returnResult().getResponseBody());
  }

  /** The owner's own setting never changes; only what guests are offered does (KAN-219). */
  @Test
  void cards_areOfferedAndTaken_onlyWhileTheLocationsStripeAccountCanCharge() {
    UUID unready =
        TwoTenants.as(
            tenant,
            () ->
                transactions.execute(status -> {
                  Location second = openLocation("side-street");
                  takeCash(second);
                  return locations.save(second).getId();
                }));
    ApiSession guest = browser(tenant);

    // No Stripe account at all, then one whose sign-up was never finished.
    cardsAreRefused(guest, unready, "none");
    stripeAccounts.connect(tenant, unready, false);
    cardsAreRefused(guest, unready, "unfinished");
    assertThat(ordersAt(unready)).isZero();
    placedStatus(unready, "cash-without-stripe", "CONFIRMED");

    long now = Instant.now().getEpochSecond();
    stripeReports(guest, unready, StripeStub.accountUpdated(unready, true, now + 10));
    await().atMost(WEBHOOK_WAIT).until(() -> offersCards(guest, unready));
    place(guest, unready, "card-ready", guestOrder(TestData.email())).expectStatus().isCreated();

    stripeReports(guest, unready, StripeStub.accountUpdated(unready, false, now + 20));
    await().atMost(WEBHOOK_WAIT).until(() -> !offersCards(guest, unready));
    cardsAreRefused(guest, unready, "stopped");

    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    owner
        .get("/api/v1/admin/locations/%s".formatted(unready))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$..paymentMethods.online")
        .isEqualTo(true);
  }

  /**
   * The card is entered while the guest still fills in the order (KAN-338), as Stripe's deferred
   * payment does: the page starts Stripe.js from the location, makes a confirmation token, places
   * the order and pays for it in one call. What is charged is the order's total, even when it is no
   * longer the quoted one, and a declined card is replaced on the same order.
   */
  @Test
  void guest_paysWithTheCardEnteredBeforeTheOrderExisted() {
    ApiSession guest = browser(tenant);
    String shown =
        new String(
            guest
                .get(locationPath(location))
                .expectStatus()
                .isOk()
                .expectBody()
                // The two public values and nothing else. With no allowedPaymentMethodTypes,
                // Elements
                // offers what the payment below does: Stripe's own choice.
                .jsonPath("$.cardPayment")
                .isEqualTo(
                    Map.of(
                        "publishableKey",
                        StripeStub.PUBLISHABLE_KEY,
                        "stripeAccount",
                        StripeStub.accountId(location)))
                .returnResult()
                .getResponseBody(),
            StandardCharsets.UTF_8);
    assertThat(shown).doesNotContain("sk_", "rk_", "whsec_", "secret", "chargesEnabled");
    guest
        .post("/api/v1/locations/%s/order-quotes".formatted(location), quoteOf(guestOrder("")))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.total")
        .isEqualTo("27.62");
    changeLocation(location -> location.changeOrderingRules(rules(new BigDecimal("2.00"))));

    JsonNode placed =
        JsonMapper.shared()
            .readTree(
                place(guest, "early-1", guestOrder(TestData.email()))
                    .expectStatus()
                    .isCreated()
                    .expectBody()
                    .returnResult()
                    .getResponseBody());
    // The page compares this with the amount it showed before it pays.
    assertThat(placed.get("totals").get("total").asString()).isEqualTo("28.62");
    String intentId = "pi_%s".formatted(TestData.hex(24));
    stubIntent(intentId, 2862);
    String pay = "%s/confirmation".formatted(guestPaymentPath(placed.get("guestToken").asString()));

    String declined = TestData.secret("ctoken_", 16);
    stubConfirmation(
        intentId,
        declined,
        aResponse()
            .withStatus(402)
            .withBody("{\"error\":{\"type\":\"card_error\",\"code\":\"card_declined\"}}"));
    guest
        .post(pay, Map.of("confirmationToken", declined))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PAYMENT_CARD_REFUSED");

    String token = TestData.secret("ctoken_", 16);
    String paid =
        """
        {"id":"%1$s","object":"payment_intent","amount":2862,"currency":"usd",\
        "status":"succeeded","client_secret":"%1$s_secret_e2e",\
        "metadata":{"tenantId":"%2$s","orderId":"%3$s","locationId":"%4$s"}}\
        """
            .formatted(intentId, tenant.getId(), placed.get("id").asString(), location);
    stubConfirmation(intentId, token, aResponse().withBody(paid));
    guest
        .post(pay, Map.of("confirmationToken", token))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("SUCCEEDED")
        .jsonPath("$.amount")
        .isEqualTo("28.62");

    // One payment for the one order, with nothing Elements would have to be told about.
    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/payment_intents"))
            .withHeader("Stripe-Account", equalTo(StripeStub.accountId(location)))
            .withRequestBody(containing("amount=2862"))
            .withRequestBody(containing("currency=usd"))
            .withRequestBody(containing("automatic_payment_methods"))
            .withRequestBody(notContaining("payment_method_types"))
            .withRequestBody(notContaining("capture_method"))
            .withRequestBody(notContaining("setup_future_usage")));
    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/payment_intents/%s/confirm".formatted(intentId)))
            .withHeader("Stripe-Account", equalTo(StripeStub.accountId(location)))
            .withRequestBody(containing(token)));
    assertThat(
            jdbc()
                .sql("select payment_status from orders where location_id = ?")
                .param(location)
                .query(String.class)
                .single())
        .isEqualTo("PAID");
  }

  /** A guest sees no card, a quote and an order with one are refused, and cash stays. */
  private void cardsAreRefused(ApiSession guest, UUID at, String key) {
    guest
        .get(locationPath(at))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.paymentMethods.online")
        .isEqualTo(false)
        .jsonPath("$.paymentMethods.cashOnPickup")
        .isEqualTo(true)
        .jsonPath("$.cardPayment")
        .doesNotExist();
    Map<String, Object> order = guestOrder(TestData.email());
    refusesTheCard(guest.post("/api/v1/locations/%s/order-quotes".formatted(at), quoteOf(order)));
    refusesTheCard(place(guest, at, "card-%s".formatted(key), order));
  }

  private static void refusesTheCard(ResponseSpec response) {
    response
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PAYMENT_METHOD_NOT_ACCEPTED")
        .jsonPath("$.detail")
        .isEqualTo("This location cannot take card payments right now");
  }

  private static boolean offersCards(ApiSession guest, UUID at) {
    return JsonMapper.shared()
        .readTree(
            guest
                .get(locationPath(at))
                .expectStatus()
                .isOk()
                .expectBody()
                .returnResult()
                .getResponseBody())
        .at("/paymentMethods/online")
        .asBoolean();
  }

  private static void stripeReports(ApiSession session, UUID at, String event) {
    StripeStub.deliverFrom(session, at, event).expectStatus().isOk();
  }

  private long ordersAt(UUID at) {
    return jdbc()
        .sql("select count(*) from orders where location_id = ?")
        .param(at)
        .query(Long.class)
        .single();
  }

  private JdbcClient jdbc() {
    return JdbcClient.create(dataSource);
  }

  private static String locationPath(UUID at) {
    return "/api/v1/locations/%s".formatted(at);
  }

  /** What an order's quote is asked with: the order without its guest. */
  private static Map<String, Object> quoteOf(Map<String, Object> order) {
    Map<String, Object> quote = new HashMap<>(order);
    quote.remove("guest");
    return quote;
  }

  /** Stubs a debit card behind a token, and what Stripe answers when the token pays. */
  private void stubConfirmation(String intentId, String token, ResponseDefinitionBuilder answer) {
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/confirmation_tokens/%s".formatted(token)))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"id":"%s","object":"confirmation_token",\
                        "payment_method_preview":{"type":"card","card":{"funding":"debit"}}}\
                        """
                            .formatted(token))));
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/payment_intents/%s/confirm".formatted(intentId)))
            .withRequestBody(containing(token))
            .willReturn(answer.withHeader("Content-Type", "application/json")));
  }

  @Test
  void aWrongLink_paysForNothing_andSignedInCustomersGetNoLink() {
    browser(tenant)
        .post(guestPaymentPath(OpaqueTokens.generate()), Map.of())
        .expectStatus()
        .isNotFound();
    String email = newEmail();
    saveUser(tenant, email, Role.CUSTOMER);
    ApiSession customer = browser(tenant);
    customer.signIn(email, PASSWORD);
    Map<String, Object> body = new HashMap<>(guestOrder(email));
    body.remove("guest");

    place(customer, "pay-cust-1", body)
        .expectStatus()
        .isCreated()
        .expectBody()
        .jsonPath("$.guestToken")
        .doesNotExist();
    stripeApi.verify(0, postRequestedFor(urlPathEqualTo("/v1/payment_intents")));
  }

  @Test
  void aGuestsCashOrder_needsNoCardPayment() {
    changeLocation(location ->
        location.changeSettings(
            new LocationSettings(
                new LocationSettings.PaymentMethods(true, false, true), null, null, true, null)));
    Map<String, Object> cash = new HashMap<>(guestOrder(TestData.email()));
    cash.put("paymentMethod", "CASH_ON_PICKUP");
    String token =
        JsonMapper.shared()
            .readTree(
                place(browser(tenant), "pay-cash-1", cash)
                    .expectStatus()
                    .isCreated()
                    .expectBody()
                    .returnResult()
                    .getResponseBody())
            .get("guestToken")
            .asString();

    browser(tenant)
        .post(guestPaymentPath(token), Map.of())
        .expectStatus()
        .is4xxClientError()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PAYMENT_NOT_NEEDED");
    stripeApi.verify(0, postRequestedFor(urlPathEqualTo("/v1/payment_intents")));
  }

  private static String guestPaymentPath(String token) {
    return "/api/v1/orders/lookup/%s/payment".formatted(token);
  }

  private void stubIntent(String id, long cents) {
    String intent =
        """
        {"id":"%1$s","object":"payment_intent","amount":%2$d,"currency":"usd",\
        "status":"requires_payment_method","client_secret":"%1$s_secret_e2e"}\
        """
            .formatted(id, cents);
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/payment_intents"))
            .willReturn(
                aResponse().withHeader("Content-Type", "application/json").withBody(intent)));
    stripeApi.stubFor(
        any(urlPathEqualTo("/v1/payment_intents/%s".formatted(id)))
            .willReturn(
                aResponse().withHeader("Content-Type", "application/json").withBody(intent)));
  }

  private ResponseSpec place(ApiSession session, String key, Map<String, Object> body) {
    return place(session, location, key, body);
  }

  private static ResponseSpec place(
      ApiSession session, UUID at, String key, Map<String, Object> body) {
    return session.send(
        HttpMethod.POST, path(at), body, headers -> headers.set(IdempotentRequest.HEADER, key));
  }

  private String path() {
    return path(location);
  }

  private static String path(UUID at) {
    return "/api/v1/locations/%s/orders".formatted(at);
  }

  /** Two burgers and a cola for pickup, paid online, with a tip: 21.50, tax 1.72, fee 1.00. */
  private Map<String, Object> guestOrder(String email) {
    return Map.of(
        "fulfillment", "PICKUP",
        "paymentMethod", "ONLINE",
        "tip", "2.40",
        "lines",
            List.of(
                Map.of(
                    "itemId", menu.burgerId(), "quantity", 2, "specialInstructions", "No onions"),
                Map.of("itemId", menu.colaId(), "quantity", 1)),
        "guest", Map.of("name", TestData.fullName(), "email", email, "phone", "+12125550123"));
  }

  private static Location openLocation() {
    return openLocation("main-street");
  }

  /** A location that is open every hour of every day, in New York, taking pickup and delivery. */
  static Location openLocation(String slug) {
    Location location =
        new Location(
            slug,
            "Main Street",
            new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
            "+12125550123",
            ZoneId.of("America/New_York"),
            Currency.getInstance("USD"),
            "MS-");
    // Open every hour of every day with no last-order buffer, so the test never meets closing time.
    location.replaceWeeklyHours(
        Arrays.stream(DayOfWeek.values())
            .map(day -> new OpeningWindow(day, LocalTime.MIDNIGHT, LocalTime.MIDNIGHT))
            .toList());
    location.changeOrderingRules(rules(new BigDecimal("1.00")));
    return location;
  }

  /** Taxes at 8%, a $4.00 delivery fee and the given restaurant fee, pickup and delivery on. */
  private static OrderingRules rules(BigDecimal restaurantFee) {
    BigDecimal zero = new BigDecimal("0.00");
    return new OrderingRules(
        new BigDecimal("0.08"),
        restaurantFee,
        new BigDecimal("4.00"),
        zero,
        null,
        null,
        30,
        null,
        null,
        0,
        true,
        true);
  }
}

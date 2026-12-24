package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationSettings;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;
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
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Placing orders over real HTTP (KAN-193): a guest's order is placed once whatever the retries, a
 * signed-in customer's shows in their order list, and staff, missing keys and wrong details are
 * refused. Each order pays the online fees its location's fee payer gives it (KAN-230), shown as
 * their own lines, and a guest pays by card on the restaurant's account with the token they get
 * when placing the order (KAN-229).
 */
class CheckoutE2eIT extends ApiE2eTest {

  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private TransactionTemplate transactions;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private WireMockServer stripeApi;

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
    stripeAccounts.connect(tenant, location, true);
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

  @Test
  void aWrongLink_paysForNothing_andSignedInCustomersGetNoLink() {
    stripeAccounts.connect(tenant, location, true);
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
    stripeAccounts.connect(tenant, location, true);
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
        get(urlPathEqualTo("/v1/payment_intents/%s".formatted(id)))
            .willReturn(
                aResponse().withHeader("Content-Type", "application/json").withBody(intent)));
  }

  private ResponseSpec place(ApiSession session, String key, Map<String, Object> body) {
    return session.send(
        HttpMethod.POST, path(), body, headers -> headers.set(IdempotentRequest.HEADER, key));
  }

  private String path() {
    return "/api/v1/locations/%s/orders".formatted(location);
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
    Location location =
        new Location(
            "main-street",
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

package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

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
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.order.application.OrderStatuses;
import dev.manish.dishpatch.payment.RefundSucceeded;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.BodyContentSpec;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Loyalty points on real orders (KAN-123, KAN-124, BR-015, ADR 0018): a member pays with points at
 * checkout, taken off before tax; an online order earns when it is paid and a cash order when it is
 * picked up; a cancel gives the spent points back; a partial refund takes back what was earned and
 * a full refund then gives back what was spent. Status changes and refund settlement have no HTTP
 * endpoint of their own here, so the test drives them through the services the payment provider's
 * webhook and the staff screens use.
 */
class LoyaltyOrderE2eIT extends ApiE2eTest {

  private static final String SETTINGS = "/api/v1/loyalty/settings";
  private static final String PHONE = "+12125550123";

  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private TransactionTemplate transactions;
  @Autowired private OrderStatuses statuses;
  @Autowired private PayableOrders payable;
  @Autowired private ApplicationEventPublisher events;
  @Autowired private DataSource dataSource;
  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;

  private Tenant tenant;
  private UUID location;
  private OrderMenu menu;
  private UUID customerId;
  private ApiSession customer;
  private ApiSession owner;

  @BeforeEach
  void openLocationWithProgramAndMember() {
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
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    owner
        .send(HttpMethod.PUT, SETTINGS, settings(), headers -> headers.setIfMatch("\"0\""))
        .expectStatus()
        .isOk();
    String email = newEmail();
    customerId = saveUser(tenant, email, Role.CUSTOMER).getId();
    customer = browser(tenant);
    customer.signIn(email, PASSWORD);
    owner
        .post(
            "/api/v1/loyalty/members/%s/adjustments".formatted(customerId),
            Map.of("points", 200, "reason", "Welcome"))
        .expectStatus()
        .isOk();
  }

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void pointsPaidAtCheckout_comeOffBeforeTax_earnOnPayment_andRefundsTakeThemBack() {
    // 21.50 less 5.00 for 100 points: tax 8% of 16.50 is 1.32, plus the 1.00 restaurant fee, the
    // 1.00 Dishpatch service fee an online order pays (KAN-230) and 2.40 tip.
    String orderId =
        placed(
            place(customer, "pts-1", order("ONLINE", 100))
                .expectStatus()
                .isCreated()
                .expectBody()
                .jsonPath("$.totals.discount")
                .isEqualTo("5.00")
                .jsonPath("$.totals.tax")
                .isEqualTo("1.32")
                .jsonPath("$.totals.total")
                .isEqualTo("22.22"));
    assertThat(balance()).isEqualTo(100);

    inTenant(() -> statuses.recordPaymentReceived(UUID.fromString(orderId)));
    // Two points a dollar on the 16.50 paid after the points.
    assertThat(balance()).isEqualTo(133);
    inTenant(() -> statuses.recordPaymentReceived(UUID.fromString(orderId)));
    assertThat(balance()).isEqualTo(133);

    // Half of the money takes half of the 33 points, and the guest keeps the odd one.
    refund(orderId, "11.11");
    assertThat(balance()).isEqualTo(117);
    refund(orderId, "11.11");
    assertThat(balance()).isEqualTo(200);
  }

  @Test
  void aQuote_takesThePointsOff_withoutSpendingThem_andRefusesWhatTheOrderWouldRefuse() {
    String quotes = "/api/v1/locations/%s/order-quotes".formatted(location);

    customer
        .post(quotes, order("ONLINE", 100))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.discount")
        .isEqualTo("5.00")
        .jsonPath("$.tax")
        .isEqualTo("1.32")
        .jsonPath("$.total")
        .isEqualTo("22.22");
    customer
        .post(quotes, order("ONLINE", 1_000))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOYALTY_INSUFFICIENT_POINTS");
    browser(tenant)
        .post(quotes, order("ONLINE", 100))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOYALTY_SIGN_IN_REQUIRED");

    assertThat(balance()).isEqualTo(200);
  }

  /** Checkout's "earn N points on this order" is what the order then awards (KAN-339). */
  @Test
  void aQuote_saysWhatTheOrderEarns_asItIsThenAwarded() {
    owner
        .post(
            "/api/v1/loyalty/campaigns",
            Map.of(
                "name", TestData.title(),
                "type", "FIRST_ORDER",
                "bonusPoints", 50,
                "menuItemIds", List.of(),
                "locationIds", List.of(),
                "daysOfWeek", List.of(),
                "active", true))
        .expectStatus()
        .isCreated();
    owner
        .post(
            "/api/v1/coupons",
            Map.of(
                "code", "TWO50",
                "type", "FIXED_AMOUNT",
                "amountOff", "2.50",
                "validFrom", "2026-01-01T00:00:00Z"))
        .expectStatus()
        .isCreated();
    ApiSession guest = browser(tenant);
    // Two points a dollar on 21.50; a first order adds 50, which nobody can promise a guest.
    assertThat(pointsToEarn(guest, order("ONLINE", 0))).isEqualTo(43);
    assertThat(pointsToEarn(customer, order("ONLINE", 0))).isEqualTo(93);

    // An order that came to nothing leaves the next one the first.
    String cancelled = placed(place(customer, "earn-1", order("CASH_ON_PICKUP", 0)));
    inTenant(() ->
        statuses.changeBySystem(UUID.fromString(cancelled), OrderStatus.CANCELLED, "Changed"));
    // 21.50 less the 2.50 coupon and 5.00 for 100 points leaves 14.00.
    Map<String, Object> discounted = order("ONLINE", 100);
    discounted.put("couponCode", "TWO50");
    assertThat(pointsToEarn(customer, discounted)).isEqualTo(78);
    String orderId = placed(place(customer, "earn-2", discounted));
    inTenant(() -> statuses.recordPaymentReceived(UUID.fromString(orderId)));
    assertThat(balance()).isEqualTo(200 - 100 + 78);
    assertThat(pointsToEarn(customer, order("ONLINE", 0))).isEqualTo(43);

    customer.post("/api/v1/loyalty/me/leave", Map.of()).expectStatus().is2xxSuccessful();
    assertThat(pointsToEarn(customer, order("ONLINE", 0))).isNull();
    Map<String, Object> off = new HashMap<>(settings());
    off.put("enabled", false);
    owner
        .send(HttpMethod.PUT, SETTINGS, off, headers -> headers.setIfMatch("\"1\""))
        .expectStatus()
        .isOk();
    assertThat(pointsToEarn(guest, order("ONLINE", 0))).isNull();
  }

  /** The points a quote shows, or {@code null} when it leaves them out. */
  private Integer pointsToEarn(ApiSession session, Map<String, Object> order) {
    byte[] body =
        session
            .post("/api/v1/locations/%s/order-quotes".formatted(location), order)
            .expectStatus()
            .isOk()
            .expectBody()
            .returnResult()
            .getResponseBody();
    JsonNode points = JsonMapper.shared().readTree(body).get("pointsToEarn");
    return points == null ? null : points.asInt();
  }

  @Test
  void cashOrder_earnsWhenPickedUp_andCancelGivesSpentPointsBack() {
    String cash = placed(place(customer, "cash-1", order("CASH_ON_PICKUP", 0)));
    assertThat(balance()).isEqualTo(200);
    inTenant(() -> statuses.changeBySystem(UUID.fromString(cash), OrderStatus.PICKED_UP, "Paid"));
    assertThat(balance()).isEqualTo(243);

    String cancelled = placed(place(customer, "cash-2", order("CASH_ON_PICKUP", 100)));
    assertThat(balance()).isEqualTo(143);
    inTenant(() ->
        statuses.changeBySystem(UUID.fromString(cancelled), OrderStatus.CANCELLED, "Changed"));
    assertThat(balance()).isEqualTo(243);
  }

  /** Points parked on an unpaid order still pay back what a refund took (KAN-331). */
  @Test
  void pointsParkedOnAnUnpaidOrder_payBackWhatRefundTook_whenItIsCancelled() {
    String earned = placed(place(customer, "park-1", order("ONLINE", 0)));
    inTenant(() -> statuses.recordPaymentReceived(UUID.fromString(earned)));
    assertThat(balance()).isEqualTo(243);
    final String parked = placed(place(customer, "park-2", order("ONLINE", 200)));
    assertThat(balance()).isEqualTo(43);
    spendDown(43);

    refund(earned, "27.62");
    assertThat(balance()).isZero();
    inTenant(
        () -> statuses.changeBySystem(UUID.fromString(parked), OrderStatus.CANCELLED, "Changed"));

    // 200 came back and 43 of them were owed.
    assertThat(balance()).isEqualTo(157);
  }

  /** A lost dispute takes back what the order earned, however often it is reported (KAN-331). */
  @Test
  void aLostDispute_takesBackWhatTheOrderEarned_once() {
    String orderId = placed(place(customer, "dispute-1", order("ONLINE", 0)));
    String intent = "pi_%s".formatted(TestData.hex(24));
    stripeOrders.started(tenant, UUID.fromString(orderId), intent, PaymentStatus.SUCCEEDED);
    inTenant(() -> statuses.recordPaymentReceived(UUID.fromString(orderId)));
    assertThat(balance()).isEqualTo(243);
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/application_fees"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"object\":\"list\",\"has_more\":false,\"data\":[]}")));
    String dispute = "dp_%s".formatted(TestData.hex(24));

    for (int report = 1; report <= 2; report++) {
      StripeStub.deliverFrom(
              browser(tenant),
              location,
              """
              {"id":"evt_%s","object":"event","type":"charge.dispute.closed","data":{"object":\
              {"id":"%s","object":"dispute","payment_intent":"%s","charge":"ch_1","amount":2762,\
              "currency":"usd","reason":"fraudulent","status":"lost"}}}\
              """
                  .formatted(TestData.hex(24), dispute, intent))
          .expectStatus()
          .isOk();
      int processed = report;
      await()
          .atMost(Duration.ofSeconds(60))
          .untilAsserted(() -> assertThat(processedEvents()).isEqualTo(processed));
      assertThat(balance()).isEqualTo(200);
    }
  }

  private int processedEvents() {
    return jdbc()
        .sql(
            """
            select count(*) from integration_events
             where tenant_id = :tenantId and status = 'PROCESSED'
            """)
        .param("tenantId", tenant.getId())
        .query(Integer.class)
        .single();
  }

  /** Takes points off the member, as staff do. */
  private void spendDown(int points) {
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    owner
        .post(
            "/api/v1/loyalty/members/%s/adjustments".formatted(customerId),
            Map.of("points", -points, "reason", "Used in the restaurant"))
        .expectStatus()
        .isOk();
  }

  @Test
  void pointsTheMemberCannotUse_orPointsFromGuests_placeNoOrder() {
    place(customer, "too-many", order("ONLINE", 1_000)).expectStatus().isEqualTo(422);
    Map<String, Object> guest = new HashMap<>(order("ONLINE", 100));
    guest.put(
        "guest", Map.of("name", TestData.fullName(), "email", TestData.email(), "phone", PHONE));
    place(browser(tenant), "guest-pts", guest)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOYALTY_SIGN_IN_REQUIRED");

    assertThat(balance()).isEqualTo(200);
    assertThat(
            jdbc()
                .sql("select count(*) from orders where tenant_id = :tenantId")
                .param("tenantId", tenant.getId())
                .query(Integer.class)
                .single())
        .isZero();
  }

  private void refund(String orderId, String amount) {
    inTenant(() -> {
      UUID order = UUID.fromString(orderId);
      Money money = Money.of(amount, "USD");
      boolean paidBackInFull = payable.recordRefund(order, money, Map.of());
      events.publishEvent(
          new RefundSucceeded(UUID.randomUUID(), order, location, money, paidBackInFull));
      return null;
    });
  }

  private <T> void inTenant(Supplier<T> work) {
    TwoTenants.as(tenant, () -> transactions.execute(status -> work.get()));
  }

  private int balance() {
    return jdbc()
        .sql(
            """
            select coalesce(max(balance), 0) from loyalty_members
             where tenant_id = :tenantId and user_id = :userId
            """)
        .param("tenantId", tenant.getId())
        .param("userId", customerId)
        .query(Integer.class)
        .single();
  }

  private JdbcClient jdbc() {
    return JdbcClient.create(dataSource);
  }

  private static String placed(ResponseSpec response) {
    byte[] body = response.expectStatus().isCreated().expectBody().returnResult().getResponseBody();
    return JsonMapper.shared().readTree(body).get("id").asString();
  }

  private static String placed(BodyContentSpec body) {
    return JsonMapper.shared().readTree(body.returnResult().getResponseBody()).get("id").asString();
  }

  private ResponseSpec place(ApiSession session, String key, Map<String, Object> body) {
    return session.send(
        HttpMethod.POST,
        "/api/v1/locations/%s/orders".formatted(location),
        body,
        headers -> headers.set(IdempotentRequest.HEADER, key));
  }

  /** Two burgers and a cola for pickup with a 2.40 tip: 21.50, tax 1.72, fee 1.00. */
  private Map<String, Object> order(String paymentMethod, int redeemPoints) {
    Map<String, Object> body = new HashMap<>();
    body.put("fulfillment", "PICKUP");
    body.put("paymentMethod", paymentMethod);
    body.put("tip", "2.40");
    body.put(
        "lines",
        List.of(
            Map.of("itemId", menu.burgerId(), "quantity", 2),
            Map.of("itemId", menu.colaId(), "quantity", 1)));
    if (redeemPoints > 0) {
      body.put("redeemPoints", redeemPoints);
    }
    return body;
  }

  /** Two points a dollar; 100 points pay 5.00, at most half the order; no signup bonus. */
  private Map<String, Object> settings() {
    return Map.ofEntries(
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
        Map.entry("locationIds", List.of(location.toString())));
  }

  private static Location openLocation() {
    Location location =
        new Location(
            "main-street",
            "Main Street",
            new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
            PHONE,
            ZoneId.of("America/New_York"),
            Currency.getInstance("USD"),
            "MS-");
    // Open every hour of every day with no last-order buffer, so the test never meets closing time.
    location.replaceWeeklyHours(
        Arrays.stream(DayOfWeek.values())
            .map(day -> new OpeningWindow(day, LocalTime.MIDNIGHT, LocalTime.MIDNIGHT))
            .toList());
    BigDecimal zero = new BigDecimal("0.00");
    location.changeOrderingRules(
        new OrderingRules(
            new BigDecimal("0.08"),
            new BigDecimal("1.00"),
            new BigDecimal("4.00"),
            zero,
            null,
            null,
            30,
            null,
            null,
            0,
            true,
            true));
    LocationSettings defaults = LocationSettings.defaults();
    location.changeSettings(
        new LocationSettings(
            new LocationSettings.PaymentMethods(true, false, true),
            defaults.tips(),
            defaults.socialLinks(),
            defaults.sendOrderEmails(),
            null));
    return location;
  }
}

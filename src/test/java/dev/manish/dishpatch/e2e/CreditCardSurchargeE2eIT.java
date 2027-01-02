package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.notContaining;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.payment.domain.PaymentAccount.AccountStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentAccountRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The credit card surcharge of option 3 (KAN-238) over real HTTP, with Stripe's API stubbed: the
 * cart check discloses the rate before checkout, the server confirms the payment once Stripe
 * reports the card's funding, a credit card pays the surcharge and a debit card none, and an item
 * refund gives back the items' share of it.
 *
 * <p>The location is in Texas, where surcharges are allowed, and its 2.9% card processing rate is
 * below the 3% network cap, so a credit card pays 2.9% of the $21.50 food subtotal: $0.62.
 */
@TestPropertySource(properties = "dishpatch.location.fees.credit-card-surcharge-enabled=true")
class CreditCardSurchargeE2eIT extends ApiE2eTest {

  @Autowired private WireMockServer stripeApi;
  @Autowired private LocationRepository locations;
  @Autowired private PaymentAccountRepository accounts;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;

  private Tenant tenant;
  private UUID location;
  private OrderMenu menu;
  private ApiSession customer;
  private JdbcClient jdbc;
  private String currentIntent;
  private String currentFunding;

  @BeforeEach
  void optionThreeLocation() {
    jdbc = JdbcClient.create(dataSource);
    tenant = newTenant();
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              Location saved = openLocation();
              // Option 3 applies only once the notice is recorded and the owner acknowledged the
              // gap.
              saved.recordSurchargeNotice(LocalDate.now(ZoneOffset.UTC).minusDays(1), null);
              saved.acknowledgeSurchargeGap(UUID.randomUUID(), Instant.now());
              saved.changeFeePayer(FeePayer.CUSTOMER_SERVICE_FEE_AND_SURCHARGE);
              location = locations.save(saved).getId();
              PaymentAccount account = new PaymentAccount(location, StripeStub.accountId(location));
              account.report(new AccountStatus(true, true, true, List.of()), Instant.now());
              accounts.saveAndFlush(account);
              menu = OrderMenu.save(categories, items, groups);
              return null;
            }));
    String email = newEmail();
    saveUser(tenant, email, Role.CUSTOMER);
    customer = browser(tenant);
    customer.signIn(email, PASSWORD);
  }

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void cartCheck_disclosesTheRate_beforeCheckout() {
    customer
        .post("/api/v1/locations/%s/cart-check".formatted(location), cart())
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.creditCardSurcharge.rate")
        .value(rate -> assertThat(new BigDecimal(rate.toString())).isEqualByComparingTo("0.029"))
        .jsonPath("$.creditCardSurcharge.disclosure")
        .isEqualTo(
            "A 2.9% surcharge is added to credit card payments. It is not greater than our cost"
                + " of accepting credit cards. Debit and prepaid cards are not surcharged.");
  }

  @Test
  void quote_saysWhatCreditAdds_besideTheTotal() {
    Map<String, Object> body = new HashMap<>(cart());
    body.put("paymentMethod", "ONLINE");

    customer
        .post("/api/v1/locations/%s/order-quotes".formatted(location), body)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.creditCardSurcharge.amount")
        .isEqualTo("0.62")
        .jsonPath("$.creditCardSurcharge.disclosure")
        .value(words -> assertThat(words.toString()).startsWith("A 2.9% surcharge"));
  }

  @Test
  void creditCard_paysTheSurcharge_beforeThePaymentIsConfirmed() {
    JsonNode order = place("credit-1");
    BigDecimal placed = new BigDecimal(order.get("totals").get("total").asString());
    // The order's own page says both totals while it is unpaid.
    JsonNode wouldAdd = order.get("totals").get("creditCardWouldAdd");
    assertThat(wouldAdd.get("amount").asString()).isEqualTo("0.62");
    assertThat(wouldAdd.get("disclosure").asString()).startsWith("A 2.9% surcharge");
    String intent = stubIntent("credit");

    confirm(order, "succeeded")
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("SUCCEEDED")
        .jsonPath("$.amount")
        .isEqualTo(placed.add(new BigDecimal("0.62")).toPlainString());

    long cents = placed.add(new BigDecimal("0.62")).movePointRight(2).longValueExact();
    stripeApi.verify(
        postRequestedFor(urlPathEqualTo("/v1/payment_intents/%s".formatted(intent)))
            .withRequestBody(containing("amount=%d".formatted(cents))));
    stripeApi.verify(
        postRequestedFor(urlPathEqualTo("/v1/payment_intents/%s/confirm".formatted(intent)))
            .withRequestBody(containing("confirmation_token=ctoken_")));
    // Stripe refuses a card confirmed with the browser's own key (KAN-330).
    stripeApi.verify(
        postRequestedFor(urlPathEqualTo("/v1/payment_intents"))
            .withRequestBody(containing("confirmation_method=manual")));
    Map<String, Object> snapshot = snapshot(order);
    assertThat((BigDecimal) snapshot.get("surcharge_rate")).isEqualByComparingTo("0.029");
    assertThat((BigDecimal) snapshot.get("surcharge_base")).isEqualByComparingTo("21.50");
    assertThat((BigDecimal) snapshot.get("credit_card_surcharge")).isEqualByComparingTo("0.62");
    assertThat(snapshot.get("card_funding")).isEqualTo("CREDIT");
    assertThat((BigDecimal) snapshot.get("total"))
        .isEqualByComparingTo(placed.add(new BigDecimal("0.62")));
  }

  /** After the bank's approval the server charges the card it priced, and nothing else. */
  @Test
  void creditCardItsBankApproved_isChargedWithTheSurcharge_onTheSecondAsk() {
    JsonNode order = place("approved-1");
    UUID orderId = UUID.fromString(order.get("id").asString());
    String intent = stubIntent("credit");
    String token = stubConfirmation("requires_action");
    pay(order, token).expectBody().jsonPath("$.status").isEqualTo("REQUIRES_ACTION");
    // Stripe notes the payment on the token it confirmed it with.
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/confirmation_tokens/%s".formatted(token)))
            .willReturn(
                json(
                    """
                    {"id":"%s","object":"confirmation_token","payment_intent":"%s"}\
                    """
                        .formatted(token, intent))));

    long charged = snapshotTotal(orderId).movePointRight(2).longValueExact();
    String approved =
        """
        {"id":"%1$s","object":"payment_intent","amount":%2$d,"currency":"usd",\
        "status":"%3$s","client_secret":"%1$s_secret_e2e",\
        "metadata":{"tenantId":"%4$s","orderId":"%5$s","locationId":"%6$s"}}\
        """;
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/payment_intents/%s".formatted(intent)))
            .willReturn(
                json(
                    approved.formatted(
                        intent,
                        charged,
                        "requires_confirmation",
                        tenant.getId(),
                        orderId,
                        location))));
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/payment_intents/%s/confirm".formatted(intent)))
            .withRequestBody(notContaining("confirmation_token"))
            .willReturn(
                json(
                    approved.formatted(
                        intent, charged, "succeeded", tenant.getId(), orderId, location))));
    pay(order, token)
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("SUCCEEDED")
        .jsonPath("$.amount")
        .isEqualTo(
            new BigDecimal(order.get("totals").get("total").asString())
                .add(new BigDecimal("0.62"))
                .toPlainString());

    // Stripe's answer settled the order at once; no webhook was needed (KAN-334).
    assertThat(
            jdbc.sql("select payment_status from orders where id = :id")
                .param("id", orderId)
                .query(String.class)
                .single())
        .isEqualTo("PAID");
    stripeApi.verify(
        2, postRequestedFor(urlPathEqualTo("/v1/payment_intents/%s/confirm".formatted(intent))));
  }

  /** The page's Elements and the payment must agree on the payment methods (KAN-338). */
  @Test
  void location_tellsElementsToTakeOnlyCards_asThePaymentDoes() {
    customer
        .get("/api/v1/locations/%s".formatted(location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.paymentMethods.online")
        .isEqualTo(true)
        .jsonPath("$.cardPayment.allowedPaymentMethodTypes")
        .isEqualTo(List.of("card"));
    JsonNode order = place("cards-only-1");
    stubIntent("debit");
    confirm(order, "succeeded");

    stripeApi.verify(
        postRequestedFor(urlPathEqualTo("/v1/payment_intents"))
            .withRequestBody(matching(".*allowed_payment_method_types[^&]*=card(&.*)?"))
            .withRequestBody(notContaining("automatic_payment_methods")));
  }

  @Test
  void debitCard_paysNoSurcharge() {
    JsonNode order = place("debit-1");
    String placed = order.get("totals").get("total").asString();
    String intent = stubIntent("debit");

    confirm(order, "succeeded").expectBody().jsonPath("$.amount").isEqualTo(placed);

    stripeApi.verify(
        postRequestedFor(urlPathEqualTo("/v1/payment_intents/%s".formatted(intent)))
            .withRequestBody(
                containing(
                    "amount=%d"
                        .formatted(new BigDecimal(placed).movePointRight(2).longValueExact()))));
    Map<String, Object> snapshot = snapshot(order);
    assertThat((BigDecimal) snapshot.get("credit_card_surcharge")).isEqualByComparingTo("0");
    assertThat(snapshot.get("card_funding")).isEqualTo("DEBIT");
  }

  @Test
  void itemRefund_givesBackTheItemsShareOfTheSurcharge() {
    JsonNode order = place("refund-1");
    stubIntent("credit");
    confirm(order, "succeeded").expectStatus().isOk();
    UUID orderId = UUID.fromString(order.get("id").asString());
    long charged = snapshotTotal(orderId).movePointRight(2).longValueExact();
    // Stripe reports the success of the surcharged total, which the verified webhook records.
    String succeeded =
        """
        {"id":"evt_%s","object":"event","type":"payment_intent.succeeded","data":{"object":\
        {"id":"%s","object":"payment_intent","amount":%d,"currency":"usd","status":"succeeded",\
        "metadata":{"tenantId":"%s","orderId":"%s","locationId":"%s"}}}}\
        """;
    StripeStub.deliverFrom(
            customer,
            location,
            succeeded.formatted(
                TestData.hex(24), currentIntent, charged, tenant.getId(), orderId, location))
        .expectStatus()
        .isOk();
    await()
        .atMost(Duration.ofSeconds(60))
        .until(() ->
            "PAID"
                .equals(
                    jdbc.sql("select payment_status from orders where id = :id")
                        .param("id", orderId)
                        .query(String.class)
                        .single()));
    String owner = newEmail();
    saveUser(tenant, owner, Role.OWNER);
    ApiSession boss = browser(tenant);
    boss.signIn(owner, PASSWORD);
    UUID burgerLine =
        jdbc.sql("select id from order_items where order_id = :order and quantity = 2")
            .param("order", UUID.fromString(order.get("id").asString()))
            .query(UUID.class)
            .single();

    // One $9.50 burger of $21.50 of food takes back 9.50 / 21.50 of the $0.62 surcharge: $0.27.
    boss.post(
            "/api/v1/orders/%s/refunds/quote".formatted(order.get("id").asString()),
            Map.of("kind", "ITEMS", "items", List.of(Map.of("lineId", burgerLine, "units", 1))))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.creditCardSurchargeShare")
        .isEqualTo("0.27")
        .jsonPath("$.itemValue")
        .isEqualTo("9.50");
  }

  @Test
  void confirmation_isRefusedWithoutToken_andForOtherCustomers() {
    JsonNode order = place("refused-1");
    String path = "/api/v1/orders/%s/payment/confirmation".formatted(order.get("id").asString());
    customer.post(path, Map.of("confirmationToken", "pm_card")).expectStatus().isBadRequest();
    String email = newEmail();
    saveUser(tenant, email, Role.CUSTOMER);
    ApiSession other = browser(tenant);
    other.signIn(email, PASSWORD);
    other
        .post(path, Map.of("confirmationToken", TestData.secret("ctoken_", 12)))
        .expectStatus()
        .isNotFound();
    browser(tenant)
        .post(path, Map.of("confirmationToken", TestData.secret("ctoken_", 12)))
        .expectStatus()
        .isUnauthorized();
  }

  @Test
  void guest_paysTheSurchargeByTheirOrdersLink_andWrongLinksPayNothing() {
    Map<String, Object> body = new HashMap<>(cart());
    body.put("paymentMethod", "ONLINE");
    body.put("tip", "2.40");
    body.put(
        "guest", Map.of("name", TestData.fullName(), "email", newEmail(), "phone", "+15125550123"));
    ApiSession guest = browser(tenant);
    JsonNode order =
        JsonMapper.shared()
            .readTree(
                guest
                    .send(
                        HttpMethod.POST,
                        "/api/v1/locations/%s/orders".formatted(location),
                        body,
                        headers -> headers.set(IdempotentRequest.HEADER, "guest-credit-1"))
                    .expectStatus()
                    .isCreated()
                    .expectBody()
                    .returnResult()
                    .getResponseBody());
    String path =
        "/api/v1/orders/lookup/%s/payment/confirmation"
            .formatted(order.get("guestToken").asString());
    stubIntent("credit");
    String token = stubConfirmation("succeeded");

    guest.post(path, Map.of("confirmationToken", "pm_card")).expectStatus().isBadRequest();
    browser(tenant)
        .post(
            "/api/v1/orders/lookup/%s/payment/confirmation".formatted(OpaqueTokens.generate()),
            Map.of("confirmationToken", token))
        .expectStatus()
        .isNotFound();
    guest
        .post(path, Map.of("confirmationToken", token))
        .expectStatus()
        .isOk()
        .expectHeader()
        .cacheControl(CacheControl.noStore())
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("SUCCEEDED")
        .jsonPath("$.amount")
        .isEqualTo(
            new BigDecimal(order.get("totals").get("total").asString())
                .add(new BigDecimal("0.62"))
                .toPlainString());

    Map<String, Object> snapshot = snapshot(order);
    assertThat((BigDecimal) snapshot.get("credit_card_surcharge")).isEqualByComparingTo("0.62");
    assertThat(snapshot.get("card_funding")).isEqualTo("CREDIT");
  }

  private ResponseSpec confirm(JsonNode order, String status) {
    return pay(order, stubConfirmation(status));
  }

  private ResponseSpec pay(JsonNode order, String token) {
    return customer
        .post(
            "/api/v1/orders/%s/payment/confirmation".formatted(order.get("id").asString()),
            Map.of("confirmationToken", token))
        .expectStatus()
        .isOk();
  }

  /** Stubs Stripe's confirmation of the current intent and the token's card funding. */
  private String stubConfirmation(String status) {
    String token = TestData.secret("ctoken_", 16);
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/payment_intents/%s/confirm".formatted(currentIntent)))
            .willReturn(json(intentJson(currentIntent, status))));
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/confirmation_tokens/%s".formatted(token)))
            .willReturn(
                json(
                    """
                    {"id":"%s","object":"confirmation_token",\
                    "payment_method_preview":{"type":"card","card":{"brand":"visa",\
                    "funding":"%s","last4":"4242"}}}\
                    """
                        .formatted(token, currentFunding))));
    return token;
  }

  /** Stubs a new PaymentIntent, its update, and the funding the next card reports. */
  private String stubIntent(String funding) {
    currentIntent = "pi_%s".formatted(TestData.hex(24));
    currentFunding = funding;
    String body = intentJson(currentIntent, "requires_payment_method");
    stripeApi.stubFor(post(urlPathEqualTo("/v1/payment_intents")).willReturn(json(body)));
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/payment_intents/%s".formatted(currentIntent)))
            .willReturn(json(body)));
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/payment_intents/%s".formatted(currentIntent)))
            .willReturn(json(body)));
    return currentIntent;
  }

  private static String intentJson(String id, String status) {
    String intent =
        """
        {"id":"%1$s","object":"payment_intent","amount":2762,"currency":"usd",\
        "status":"%2$s","client_secret":"%1$s_secret_e2e"}\
        """;
    return intent.formatted(id, status);
  }

  private static ResponseDefinitionBuilder json(String body) {
    return aResponse().withHeader("Content-Type", "application/json").withBody(body);
  }

  private JsonNode place(String key) {
    Map<String, Object> body = new HashMap<>(cart());
    body.put("paymentMethod", "ONLINE");
    body.put("tip", "2.40");
    return JsonMapper.shared()
        .readTree(
            customer
                .send(
                    HttpMethod.POST,
                    "/api/v1/locations/%s/orders".formatted(location),
                    body,
                    headers -> headers.set(IdempotentRequest.HEADER, key))
                .expectStatus()
                .isCreated()
                .expectBody()
                .returnResult()
                .getResponseBody());
  }

  private BigDecimal snapshotTotal(UUID orderId) {
    return jdbc.sql("select total from orders where id = :id")
        .param("id", orderId)
        .query(BigDecimal.class)
        .single();
  }

  private Map<String, Object> snapshot(JsonNode order) {
    return jdbc.sql(
            """
            select surcharge_rate, surcharge_base, credit_card_surcharge, card_funding, total
              from orders where id = :id
            """)
        .param("id", UUID.fromString(order.get("id").asString()))
        .query()
        .singleRow();
  }

  /** Two $9.50 burgers and a $2.50 cola for pickup: $21.50 of food. */
  private Map<String, Object> cart() {
    return Map.of(
        "fulfillment",
        "PICKUP",
        "lines",
        List.of(
            Map.of("itemId", menu.burgerId(), "quantity", 2),
            Map.of("itemId", menu.colaId(), "quantity", 1)));
  }

  private static Location openLocation() {
    Location location =
        new Location(
            "main-%s".formatted(TestData.hex(6)),
            "Main Street",
            new PostalAddress("1 Congress Ave", null, "Austin", "TX", "78701", "US"),
            "+15125550123",
            ZoneId.of("America/Chicago"),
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
    return location;
  }
}

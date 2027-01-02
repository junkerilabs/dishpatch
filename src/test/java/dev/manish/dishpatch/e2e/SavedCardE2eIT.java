package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Saved cards over real HTTP, with Stripe's API stubbed (KAN-113): a customer's first need makes
 * one Stripe customer on the restaurant's account, they list and remove only their own cards, and
 * an order paid with a saved card is paid for that customer. The card itself never reaches the API.
 */
class SavedCardE2eIT extends ApiE2eTest {

  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private TransactionTemplate transactions;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private WireMockServer stripeApi;
  @Autowired private DataSource dataSource;

  private final String customerId = "cus_%s".formatted(TestData.hex(14));
  private Tenant tenant;
  private UUID location;
  private OrderMenu menu;
  private ApiSession customer;

  @BeforeEach
  void openLocationThatTakesCards() {
    tenant = newTenant();
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              location = locations.save(CheckoutE2eIT.openLocation("main-street")).getId();
              menu = OrderMenu.save(categories, items, groups);
              return null;
            }));
    stripeAccounts.connect(tenant, location, true);
    customer = signedIn(Role.CUSTOMER);
    stub(
        "/v1/customers/%s".formatted(customerId),
        "{\"id\":\"%s\",\"object\":\"customer\",\"deleted\":true}".formatted(customerId));
    stub("/v1/customers", "{\"id\":\"%s\",\"object\":\"customer\"}".formatted(customerId));
    stub(
        "/v1/customer_sessions",
        """
        {"object":"customer_session","client_secret":"cuss_e2e","expires_at":1893456000}\
        """);
    stub(
        "/v1/setup_intents",
        """
        {"id":"seti_e2e","object":"setup_intent","client_secret":"seti_e2e_secret"}\
        """);
  }

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void app_getsItsOwnForm_andTheWebsiteKeepsItsOwn() {
    // Stripe's kit for phones asks for the customer beside the secret.
    customer
        .post(path("/session?form=APP"), null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.customerId")
        .isEqualTo(customerId);
    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/customer_sessions"))
            .withRequestBody(containing("mobile_payment_element")));

    customer.post(path("/session?form=WEB"), null).expectStatus().isOk();
    customer
        .post(path("/session"), null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.customerId")
        .doesNotExist();
    stripeApi.verify(
        2,
        postRequestedFor(urlPathEqualTo("/v1/customer_sessions"))
            .withRequestBody(containing("components[payment_element]")));

    customer.post(path("/session?form=PAPER"), null).expectStatus().isBadRequest();
  }

  @Test
  void aCustomer_savesListsAndRemovesCards_underOneStripeCustomer() {
    customer.get(path()).expectStatus().isOk().expectBody().json("[]");

    customer
        .post(path("/session"), null)
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals("Cache-Control", "no-store")
        .expectBody()
        .jsonPath("$.customerSessionClientSecret")
        .isEqualTo("cuss_e2e")
        .jsonPath("$.publishableKey")
        .isEqualTo(StripeStub.PUBLISHABLE_KEY)
        .jsonPath("$.stripeAccount")
        .isEqualTo(StripeStub.accountId(location));
    customer
        .post(path("/setup"), null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.clientSecret")
        .isEqualTo("seti_e2e_secret");
    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/customers"))
            .withHeader("Stripe-Account", equalTo(StripeStub.accountId(location))));

    String card =
        """
        {"id":"pm_e2e","object":"payment_method","type":"card",\
        "card":{"brand":"visa","last4":"4242","exp_month":12,"exp_year":2030}}\
        """;
    String cards = "/v1/customers/%s/payment_methods".formatted(customerId);
    stripeApi.stubFor(
        get(urlPathEqualTo(cards))
            .willReturn(
                json("{\"object\":\"list\",\"data\":[%s],\"has_more\":false}".formatted(card))));
    stub("%s/pm_e2e".formatted(cards), card);
    stub("/v1/payment_methods/pm_e2e/detach", card);
    customer
        .get(path())
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.length()")
        .isEqualTo(1)
        .jsonPath("$[0].id")
        .isEqualTo("pm_e2e")
        .jsonPath("$[0].last4")
        .isEqualTo("4242")
        .jsonPath("$[0].isDefault")
        .isEqualTo(true);

    // Another customer has no Stripe customer here, so the card is not theirs to see or remove.
    ApiSession other = signedIn(Role.CUSTOMER);
    other.get(path()).expectStatus().isOk().expectBody().json("[]");
    makeDefault(other, "pm_e2e").expectStatus().isNotFound();
    makeDefault(customer, "pm_e2e").expectStatus().isNoContent();
    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/customers/%s".formatted(customerId)))
            .withRequestBody(containing("invoice_settings[default_payment_method]=pm_e2e")));
    delete(other, "pm_e2e").expectStatus().isNotFound();
    delete(customer, "pm_e2e").expectStatus().isNoContent();
    stripeApi.verify(1, postRequestedFor(urlPathEqualTo("/v1/payment_methods/pm_e2e/detach")));
    assertThat(
            JdbcClient.create(dataSource)
                .sql(
                    """
                    select external_id from payment_customers where tenant_id = :tenantId
                    """)
                .param("tenantId", tenant.getId())
                .query(String.class)
                .list())
        .containsExactly(customerId);
  }

  @Test
  void deletingTheAccount_deletesTheCardsAtStripe() {
    customer.post(path("/session"), null).expectStatus().isOk();
    customer
        .get("/api/v1/me/export")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.sections.savedCardAccounts[0].stripeCustomer")
        .isEqualTo(customerId);

    customer
        .post("/api/v1/me/deletion", Map.of("currentPassword", PASSWORD))
        .expectStatus()
        .isNoContent();

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() ->
            stripeApi.verify(
                1,
                deleteRequestedFor(urlPathEqualTo("/v1/customers/%s".formatted(customerId)))
                    .withHeader("Stripe-Account", equalTo(StripeStub.accountId(location)))));
  }

  @Test
  void orderPaidWithSavedCard_isPaidForItsCustomer() {
    customer.post(path("/session"), null).expectStatus().isOk();
    String order = place().get("id").asString();
    String intent = "pi_%s".formatted(TestData.hex(24));
    String body =
        """
        {"id":"%1$s","object":"payment_intent","amount":2762,"currency":"usd",\
        "status":"%2$s","client_secret":"%1$s_secret_e2e",\
        "metadata":{"tenantId":"%3$s","orderId":"%4$s","locationId":"%5$s"}}\
        """;
    stub(
        "/v1/payment_intents",
        body.formatted(intent, "requires_payment_method", tenant.getId(), order, location));
    stub(
        "/v1/payment_intents/%s".formatted(intent),
        body.formatted(intent, "requires_payment_method", tenant.getId(), order, location));
    stub(
        "/v1/payment_intents/%s/confirm".formatted(intent),
        body.formatted(intent, "succeeded", tenant.getId(), order, location));
    stub(
        "/v1/confirmation_tokens/ctoken_saved",
        """
        {"id":"ctoken_saved","object":"confirmation_token","payment_method_preview":\
        {"type":"card","customer":"%s","card":{"funding":"debit"}}}\
        """
            .formatted(customerId));

    customer
        .post(
            "/api/v1/orders/%s/payment/confirmation".formatted(order),
            Map.of("confirmationToken", "ctoken_saved"))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("SUCCEEDED");

    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/payment_intents/%s".formatted(intent)))
            .withRequestBody(containing("customer=%s".formatted(customerId))));
  }

  @Test
  void onlyConfirmedCustomers_ofKnownLocations_haveSavedCards() {
    browser(tenant).get(path()).expectStatus().isUnauthorized();
    browser(tenant).post(path("/setup"), null).expectStatus().isUnauthorized();
    signedIn(Role.OWNER).get(path()).expectStatus().isForbidden();
    customer
        .get("/api/v1/locations/%s/saved-cards".formatted(UUID.randomUUID()))
        .expectStatus()
        .isNotFound();
  }

  private JsonNode place() {
    return JsonMapper.shared()
        .readTree(
            customer
                .send(
                    HttpMethod.POST,
                    "/api/v1/locations/%s/orders".formatted(location),
                    Map.of(
                        "fulfillment", "PICKUP",
                        "paymentMethod", "ONLINE",
                        "tip", "2.40",
                        "lines",
                            List.of(
                                Map.of("itemId", menu.burgerId(), "quantity", 2),
                                Map.of("itemId", menu.colaId(), "quantity", 1))),
                    headers -> headers.set(IdempotentRequest.HEADER, "saved-1"))
                .expectStatus()
                .isCreated()
                .expectBody()
                .returnResult()
                .getResponseBody());
  }

  private ResponseSpec delete(ApiSession session, String card) {
    return session.send(HttpMethod.DELETE, path("/%s".formatted(card)), null, headers -> {});
  }

  private ResponseSpec makeDefault(ApiSession session, String card) {
    return session.send(HttpMethod.PUT, path("/%s/default".formatted(card)), null, headers -> {});
  }

  private ApiSession signedIn(Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private String path() {
    return path("");
  }

  private String path(String more) {
    return "/api/v1/locations/%s/saved-cards%s".formatted(location, more);
  }

  private void stub(String url, String body) {
    stripeApi.stubFor(any(urlPathEqualTo(url)).willReturn(json(body)));
  }

  private static ResponseDefinitionBuilder json(String body) {
    return aResponse().withHeader("Content-Type", "application/json").withBody(body);
  }
}

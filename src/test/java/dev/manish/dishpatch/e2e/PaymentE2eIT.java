package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Paying for an order by card over real HTTP (KAN-111), with Stripe's API stubbed: the customer
 * gets one PaymentIntent for the stored total and asking again returns it, and only the customer or
 * a manager of the order's location may start it (BR-006).
 */
class PaymentE2eIT extends ApiE2eTest {

  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private OrderRepository orders;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private TransactionTemplate transactions;

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void customer_startsOnePaymentForTheStoredTotal_andAskingAgainReturnsIt() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String email = newEmail();
    UUID customer = saveUser(tenant, email, Role.CUSTOMER).getId();
    UUID order =
        saveOrder(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"));
    String intentId = stubIntent();
    ApiSession ana = browser(tenant);
    ana.signIn(email, PASSWORD);

    for (int ask = 0; ask < 2; ask++) {
      ana.post(path(order), Map.of())
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.clientSecret")
          .isEqualTo("%s_secret_e2e".formatted(intentId))
          .jsonPath("$.publishableKey")
          .isEqualTo(StripeStub.PUBLISHABLE_KEY)
          .jsonPath("$.status")
          .isEqualTo("REQUIRES_PAYMENT_METHOD")
          .jsonPath("$.amount")
          .isEqualTo("2.50")
          .jsonPath("$.currency")
          .isEqualTo("USD");
    }

    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/payment_intents"))
            .withHeader("Idempotency-Key", equalTo("order-%s-payment-1".formatted(order)))
            .withRequestBody(containing("amount=250"))
            .withRequestBody(containing("currency=usd")));
  }

  @Test
  void otherCustomers_andManagersElsewhere_seeNoOrder_whileItsManagerMayStartThePayment() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    final UUID order =
        saveOrder(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"));
    stubIntent();
    String otherEmail = newEmail();
    saveUser(tenant, otherEmail, Role.CUSTOMER);
    String managerEmail = newEmail();
    final UUID manager = saveUser(tenant, managerEmail, Role.MANAGER).getId();
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);

    ApiSession other = browser(tenant);
    other.signIn(otherEmail, PASSWORD);
    other.post(path(order), Map.of()).expectStatus().isNotFound();

    ApiSession boss = browser(tenant);
    boss.signIn(managerEmail, PASSWORD);
    boss.post(path(order), Map.of()).expectStatus().isNotFound();

    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/locations/%s/staff/%s".formatted(location, manager),
            null,
            headers -> {})
        .expectStatus()
        .is2xxSuccessful();
    boss.post(path(order), Map.of()).expectStatus().isOk();
  }

  @Test
  void cashOrder_takesNoCardPayment() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String email = newEmail();
    UUID customer = saveUser(tenant, email, Role.CUSTOMER).getId();
    UUID order =
        saveOrder(tenant, cola -> OrderFixtures.customerDelivery(location, customer, cola, "MS-1"));
    ApiSession ana = browser(tenant);
    ana.signIn(email, PASSWORD);

    ana.post(path(order), Map.of())
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PAYMENT_NOT_NEEDED");
  }

  /** Saves the fixture menu and an order of its cola. */
  private UUID saveOrder(Tenant tenant, Function<UUID, NewOrder> order) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              OrderMenu menu = OrderMenu.save(categories, items, groups);
              return orders.saveAndFlush(Order.place(order.apply(menu.colaId()))).getId();
            }));
  }

  /** Stripe answers a create and a read of one new intent. */
  private String stubIntent() {
    String id = "pi_%s".formatted(TestData.hex(24));
    String intent =
        """
        {"id":"%1$s","object":"payment_intent","amount":250,"currency":"usd",\
        "status":"requires_payment_method","client_secret":"%1$s_secret_e2e"}\
        """
            .formatted(id);
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/payment_intents"))
            .willReturn(
                aResponse().withHeader("Content-Type", "application/json").withBody(intent)));
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/payment_intents/%s".formatted(id)))
            .willReturn(
                aResponse().withHeader("Content-Type", "application/json").withBody(intent)));
    return id;
  }

  private static String path(UUID order) {
    return "/api/v1/orders/%s/payment".formatted(order);
  }
}

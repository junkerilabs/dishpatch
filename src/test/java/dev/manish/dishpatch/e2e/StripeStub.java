package dev.manish.dishpatch.e2e;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.stripe.net.Webhook;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationIntegration;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationIntegrationRepository;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.payment.domain.PaymentAccount.AccountStatus;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentAccountRepository;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Stands in for Stripe's API with an in-process WireMock server, and saves locations that take card
 * payments through it. Tests stub the calls they expect and reset the stub afterwards.
 */
@TestConfiguration(proxyBeanMethods = false)
class StripeStub {

  /** The webhook secret every test location gets. */
  static final String WEBHOOK_SECRET = TestData.secret("whsec_", 32);

  /** The platform's publishable key, which every location's checkout uses. */
  static final String PUBLISHABLE_KEY = TestData.secret("pk_test_", 24);

  /**
   * The connected account a test location's Stripe calls go to.
   *
   * @param location the location
   * @return Stripe's id for its account
   */
  static String accountId(UUID location) {
    return "acct_%s".formatted(location.toString().replace("-", "").substring(0, 16));
  }

  /**
   * Delivers a webhook as Stripe does, with the raw body and its signature header.
   *
   * @param session any browser session of the restaurant
   * @param location the location whose webhook address it goes to
   * @param event the event's JSON
   * @param signature the Stripe-Signature header
   * @return the response
   */
  static ResponseSpec deliver(ApiSession session, UUID location, String event, String signature) {
    return session.send(
        HttpMethod.POST,
        "/webhooks/stripe/%s".formatted(location),
        event.getBytes(StandardCharsets.UTF_8),
        headers -> headers.set("Stripe-Signature", signature));
  }

  /**
   * Signs a payload with the test locations' webhook secret, now, as Stripe signs it.
   *
   * @param payload the raw body
   * @return the Stripe-Signature header
   */
  static String signed(String payload) {
    return signed(payload, WEBHOOK_SECRET);
  }

  /**
   * Signs a payload with the given webhook secret, now, as Stripe signs it.
   *
   * @param payload the raw body
   * @param secret the webhook secret
   * @return the Stripe-Signature header
   */
  static String signed(String payload, String secret) {
    try {
      long timestamp = Instant.now().getEpochSecond();
      String signature =
          Webhook.Util.computeHmacSha256(secret, "%d.%s".formatted(timestamp, payload));
      return "t=%d,v1=%s".formatted(timestamp, signature);
    } catch (NoSuchAlgorithmException | InvalidKeyException e) {
      throw new IllegalStateException(e);
    }
  }

  @Bean(initMethod = "start", destroyMethod = "stop")
  WireMockServer stripeApi() {
    return new WireMockServer(WireMockConfiguration.options().dynamicPort());
  }

  @Bean
  DynamicPropertyRegistrar stripeProperties(WireMockServer stripeApi) {
    return registry -> {
      registry.add("dishpatch.stripe.api-base", stripeApi::baseUrl);
      registry.add("dishpatch.stripe.max-network-retries", () -> 0);
      registry.add("dishpatch.stripe.platform.publishable-key", () -> PUBLISHABLE_KEY);
    };
  }

  @Bean
  StripeAccounts stripeAccounts(
      LocationRepository locations,
      LocationIntegrationRepository integrations,
      PaymentAccountRepository accounts,
      SecretCipher cipher,
      TransactionTemplate transactions) {
    return new StripeAccounts(locations, integrations, accounts, cipher, transactions);
  }

  @Bean
  Orders stripeOrders(
      OrderRepository orders,
      PaymentRepository payments,
      MenuCategoryRepository categories,
      MenuItemRepository items,
      ModifierGroupRepository groups,
      TransactionTemplate transactions) {
    return new Orders(
        orders, payments, categories, items, groups, transactions, new ConcurrentHashMap<>());
  }

  /**
   * Saves orders sold from the fixture menu, and their card payments. A restaurant's menu is saved
   * with its first order and kept in {@code menus}, since a second copy would clash on its names
   * and order.
   */
  record Orders(
      OrderRepository orders,
      PaymentRepository payments,
      MenuCategoryRepository categories,
      MenuItemRepository items,
      ModifierGroupRepository groups,
      TransactionTemplate transactions,
      Map<UUID, OrderMenu> menus) {

    /**
     * Saves an order of the fixture menu's cola, and the menu with the restaurant's first order.
     *
     * @param tenant the restaurant
     * @param order the order, given the cola's id
     * @return the order id
     */
    UUID save(Tenant tenant, Function<UUID, NewOrder> order) {
      return TwoTenants.as(
          tenant,
          () ->
              transactions.execute(status -> {
                OrderMenu menu =
                    menus.computeIfAbsent(
                        tenant.getId(), id -> OrderMenu.save(categories, items, groups));
                return orders.saveAndFlush(Order.place(order.apply(menu.colaId()))).getId();
              }));
    }

    /**
     * Records a card payment started for an order, with a status no webhook has changed yet.
     *
     * @param tenant the restaurant
     * @param orderId the order
     * @param intentId the Stripe PaymentIntent
     * @param status the stored status
     */
    void started(Tenant tenant, UUID orderId, String intentId, PaymentStatus status) {
      started(tenant, orderId, intentId, status, 1);
    }

    /**
     * Records a numbered card payment attempt for an order, such as a later one after a payment.
     *
     * @param tenant the restaurant
     * @param orderId the order
     * @param intentId the Stripe PaymentIntent
     * @param status the stored status
     * @param attempt which attempt this is, from 1
     */
    void started(Tenant tenant, UUID orderId, String intentId, PaymentStatus status, int attempt) {
      TwoTenants.as(
          tenant,
          () ->
              transactions.execute(state -> {
                Order order = orders.findById(orderId).orElseThrow();
                return payments.saveAndFlush(
                    Payment.stripe(
                        orderId,
                        order.getLocationId(),
                        attempt,
                        intentId,
                        status,
                        order.getTotal()));
              }));
    }

    /**
     * Records that an order's card payment succeeded, as verified webhooks do.
     *
     * @param tenant the restaurant
     * @param orderId the order
     * @param intentId the Stripe PaymentIntent
     */
    void paid(Tenant tenant, UUID orderId, String intentId) {
      TwoTenants.as(
          tenant,
          () ->
              transactions.execute(status -> {
                Order order = orders.findById(orderId).orElseThrow();
                order.recordPaymentReceived();
                orders.saveAndFlush(order);
                return payments.saveAndFlush(
                    Payment.stripe(
                        orderId,
                        order.getLocationId(),
                        1,
                        intentId,
                        PaymentStatus.SUCCEEDED,
                        order.getTotal()));
              }));
    }
  }

  /** Saves locations that take card payments through a connected Stripe account. */
  record StripeAccounts(
      LocationRepository locations,
      LocationIntegrationRepository integrations,
      PaymentAccountRepository accounts,
      SecretCipher cipher,
      TransactionTemplate transactions) {

    /**
     * Saves a location with a connected account that Stripe lets take charges, named by {@link
     * #accountId(UUID)}. Until KAN-217 moves webhooks to the platform's Connect endpoint, the
     * location also keeps its old Stripe settings, encrypted as the settings screen saves them.
     *
     * @param tenant the restaurant
     * @return the location id
     */
    UUID saveLocation(Tenant tenant) {
      return saveLocation(tenant, true);
    }

    /**
     * Saves a location with a connected account, which Stripe may not let take charges yet, as
     * while the restaurant is still onboarding.
     *
     * @param tenant the restaurant
     * @param chargesEnabled whether Stripe lets the account take charges
     * @return the location id
     */
    UUID saveLocation(Tenant tenant, boolean chargesEnabled) {
      UUID location = saveUnconnectedLocation(tenant);
      TwoTenants.as(
          tenant,
          () ->
              transactions.execute(status -> {
                PaymentAccount account = new PaymentAccount(location, accountId(location));
                account.report(
                    new AccountStatus(chargesEnabled, chargesEnabled, chargesEnabled, List.of()),
                    Instant.now());
                accounts.saveAndFlush(account);
                // The old per-location settings stay complete until KAN-232 removes them; only
                // the webhook secret is still read.
                LocationIntegration stripe =
                    new LocationIntegration(location, IntegrationProvider.STRIPE);
                stripe.replaceSettings(Map.of("publishableKey", TestData.secret("pk_test_", 24)));
                stripe.putSecret(
                    "secretKey",
                    encrypt(tenant, location, "secretKey", TestData.secret("sk_test_", 24)));
                stripe.putSecret(
                    "webhookSecret", encrypt(tenant, location, "webhookSecret", WEBHOOK_SECRET));
                stripe.enable();
                return integrations.saveAndFlush(stripe);
              }));
      return location;
    }

    /**
     * Saves a location that has not connected a Stripe account yet.
     *
     * @param tenant the restaurant
     * @return the location id
     */
    UUID saveUnconnectedLocation(Tenant tenant) {
      return TwoTenants.as(
          tenant,
          () ->
              transactions.execute(status ->
                  locations
                      .save(
                          new Location(
                              "main-%s".formatted(TestData.hex(6)),
                              "Main Street",
                              new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
                              "+12125550123",
                              ZoneId.of("America/New_York"),
                              Currency.getInstance("USD"),
                              "MS-"))
                      .getId()));
    }

    private String encrypt(Tenant tenant, UUID location, String name, String plain) {
      return cipher.encrypt(
          plain,
          LocationIntegrations.secretContext(
              tenant.getId(), location, IntegrationProvider.STRIPE, name));
    }
  }
}

package dev.manish.dishpatch.e2e;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.stripe.net.Webhook;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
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

  /** The secret that signs the platform's Connect webhooks. */
  static final String WEBHOOK_SECRET = TestData.secret("whsec_", 32);

  /** The secret that signs the platform's own webhooks, such as application fees. */
  static final String PLATFORM_WEBHOOK_SECRET = TestData.secret("whsec_", 32);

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
   * An event as Stripe sends it about a location's connected account, which it names at the top.
   *
   * @param location the location
   * @param event the event's JSON object, without {@code account}
   * @return the event naming the location's account
   */
  static String fromAccount(UUID location, String event) {
    return "{\"account\":\"%s\",%s".formatted(accountId(location), event.substring(1));
  }

  /**
   * Stripe's report of what a location's connected account can do.
   *
   * @param location the location
   * @param chargesEnabled whether Stripe lets the account take charges
   * @param created when Stripe reported it, in seconds since the epoch
   * @return the event's JSON object, without {@code account}
   */
  static String accountUpdated(UUID location, boolean chargesEnabled, long created) {
    String event =
        """
        {"id":"evt_%s","object":"event","type":"account.updated","created":%d,\
        "data":{"object":{"id":"%s","object":"account","charges_enabled":%s,\
        "payouts_enabled":%s,"details_submitted":true,\
        "requirements":{"past_due":[],"currently_due":[]}}}}\
        """;
    return event.formatted(
        TestData.hex(24), created, accountId(location), chargesEnabled, chargesEnabled);
  }

  /**
   * Delivers an event about a location's account to the Connect webhook, signed as Stripe signs it.
   *
   * @param session any browser session
   * @param location the location whose account the event is about
   * @param event the event's JSON object, without {@code account}
   * @return the response
   */
  static ResponseSpec deliverFrom(ApiSession session, UUID location, String event) {
    String sent = fromAccount(location, event);
    return deliver(session, sent, signed(sent));
  }

  /**
   * Delivers a webhook to the Connect endpoint as Stripe does, with the raw body and its signature.
   *
   * @param session any browser session
   * @param event the event's JSON
   * @param signature the Stripe-Signature header
   * @return the response
   */
  static ResponseSpec deliver(ApiSession session, String event, String signature) {
    return send(session, "/webhooks/stripe/connect", event, signature);
  }

  /**
   * Delivers a webhook to the platform endpoint as Stripe does, with the raw body and its
   * signature.
   *
   * @param session any browser session
   * @param event the event's JSON
   * @param signature the Stripe-Signature header
   * @return the response
   */
  static ResponseSpec deliverToPlatform(ApiSession session, String event, String signature) {
    return send(session, "/webhooks/stripe/platform", event, signature);
  }

  private static ResponseSpec send(
      ApiSession session, String path, String event, String signature) {
    return session.send(
        HttpMethod.POST,
        path,
        event.getBytes(StandardCharsets.UTF_8),
        headers -> headers.set("Stripe-Signature", signature));
  }

  /**
   * Signs a payload with the Connect webhook secret, now, as Stripe signs it.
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
  WireMockServer stripeApi(SimulatedTerminal terminal) {
    return new WireMockServer(WireMockConfiguration.options().dynamicPort().extensions(terminal));
  }

  @Bean
  SimulatedTerminal simulatedTerminal() {
    return new SimulatedTerminal();
  }

  @Bean
  DynamicPropertyRegistrar stripeProperties(WireMockServer stripeApi) {
    return registry -> {
      registry.add("dishpatch.stripe.api-base", stripeApi::baseUrl);
      registry.add("dishpatch.stripe.max-network-retries", () -> 0);
      registry.add("dishpatch.stripe.platform.publishable-key", () -> PUBLISHABLE_KEY);
      registry.add("dishpatch.stripe.platform.connect-webhook-secret", () -> WEBHOOK_SECRET);
      registry.add("dishpatch.stripe.platform.webhook-secret", () -> PLATFORM_WEBHOOK_SECRET);
    };
  }

  @Bean
  StripeAccounts stripeAccounts(
      LocationRepository locations,
      PaymentAccountRepository accounts,
      TransactionTemplate transactions) {
    return new StripeAccounts(locations, accounts, transactions);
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
                        order.getTotal(),
                        order.getFees().dishpatchFee(),
                        order.getFees().estimatedProcessingFee()));
              }));
    }
  }

  /** Saves locations that take card payments through a connected Stripe account. */
  record StripeAccounts(
      LocationRepository locations,
      PaymentAccountRepository accounts,
      TransactionTemplate transactions) {

    /**
     * Saves a location with a connected account that Stripe lets take charges, named by {@link
     * #accountId(UUID)}.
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
      connect(tenant, location, chargesEnabled);
      return location;
    }

    /**
     * Connects a saved location to a Stripe account, named by {@link #accountId(UUID)}.
     *
     * @param tenant the restaurant
     * @param location the location
     * @param chargesEnabled whether Stripe lets the account take charges
     */
    void connect(Tenant tenant, UUID location, boolean chargesEnabled) {
      TwoTenants.as(
          tenant,
          () ->
              transactions.execute(status -> {
                PaymentAccount account = new PaymentAccount(location, accountId(location));
                account.report(
                    new AccountStatus(chargesEnabled, chargesEnabled, chargesEnabled, List.of()),
                    Instant.now());
                return accounts.saveAndFlush(account);
              }));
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
  }
}

package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.notContaining;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static dev.manish.dishpatch.support.Mailbox.text;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.pricing.DishpatchFee;
import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestStaff;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.json.JsonMapper;

/**
 * Paying for an order by card over real HTTP (KAN-111, KAN-119), with Stripe's API stubbed: the
 * customer gets one PaymentIntent for the stored total and asking again returns it, and only the
 * customer or a manager of the order's location may start it (BR-006).
 */
class PaymentE2eIT extends ApiE2eTest {

  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private DataSource dataSource;

  private static final String PAUSED = "Card payments are paused at Main Street";
  private static final String DISCONNECTED = "Stripe was disconnected at Main Street";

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
          .jsonPath("$.stripeAccount")
          .isEqualTo(StripeStub.accountId(location))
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
            .withHeader("Stripe-Account", equalTo(StripeStub.accountId(location)))
            .withRequestBody(containing("amount=250"))
            .withRequestBody(containing("currency=usd"))
            .withRequestBody(notContaining("application_fee_amount")));
  }

  /** Stripe's own answer settles a payment whose webhook never comes (KAN-334). */
  @Test
  void aPaymentStripeSaysSucceeded_paysItsOrder_withoutAnyWebhook() {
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
    ana.post(path(order), Map.of()).expectStatus().isOk();
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/payment_intents/%s".formatted(intentId)))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"id":"%s","object":"payment_intent","amount":250,"currency":"usd",\
                        "status":"succeeded","client_secret":"x",\
                        "metadata":{"tenantId":"%s","orderId":"%s","locationId":"%s"}}\
                        """
                            .formatted(intentId, tenant.getId(), order, location))));

    ana.post(path(order), Map.of())
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("SUCCEEDED");

    assertThat(paymentStatus(JdbcClient.create(dataSource), order)).isEqualTo("PAID");
    // The order is paid, so asking again starts nothing.
    ana.post(path(order), Map.of())
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("ORDER_ALREADY_PAID");
  }

  @Test
  void theOrdersDishpatchFee_isTheApplicationFee_andStripesFeeIdIsKept() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String email = newEmail();
    UUID customer = saveUser(tenant, email, Role.CUSTOMER).getId();
    UUID order =
        saveOrder(
            tenant,
            cola ->
                OrderFixtures.withFees(
                    OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"),
                    FeePayer.CUSTOMER_PLATFORM_FEE,
                    DishpatchFee.of(Money.of("1.00", "USD")),
                    Optional.empty()));
    ApiSession ana = browser(tenant);
    ana.signIn(email, PASSWORD);
    String intentId = startPayment(ana, order);

    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/payment_intents"))
            .withRequestBody(containing("amount=350"))
            .withRequestBody(containing("application_fee_amount=100")));
    String charged =
        event(
            "charge.succeeded",
            """
            {"id":"ch_%s","object":"charge","payment_intent":"%s","amount":350,\
            "currency":"usd","status":"succeeded","application_fee":"fee_%s"}\
            """
                .formatted(TestData.hex(24), intentId, TestData.hex(12)));
    StripeStub.deliverFrom(ana, location, charged).expectStatus().isOk();

    JdbcClient jdbc = JdbcClient.create(dataSource);
    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() ->
            assertThat(
                    jdbc.sql(
                            "select coalesce(application_fee_id, '') from payments where"
                                + " external_id = ?")
                        .param(intentId)
                        .query(String.class)
                        .single())
                .startsWith("fee_"));
    assertThat(
            jdbc.sql("select application_fee from payments where external_id = ?")
                .param(intentId)
                .query(BigDecimal.class)
                .single())
        .isEqualByComparingTo("1.00");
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
  void unknownPaymentWebhookForOwnOrder_isRetriedNotIgnored_andStoredWithoutPii() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID order =
        saveOrder(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"));
    String eventId = "evt_%s".formatted(TestData.hex(24));
    String billingEmail = TestData.email();
    String body =
        """
        {"id":"%s","object":"event","type":"payment_intent.succeeded","data":{"object":\
        {"id":"pi_unknown_%s","object":"payment_intent","status":"succeeded","amount":250,\
        "currency":"usd","receipt_email":"%s",\
        "payment_method_details":{"card":{"brand":"visa","last4":"4242"}},\
        "metadata":{"orderId":"%s"}}}}\
        """
            .formatted(eventId, TestData.hex(16), billingEmail, order);

    StripeStub.deliverFrom(browser(tenant), location, body).expectStatus().isOk();

    JdbcClient jdbc = JdbcClient.create(dataSource);
    // This restaurant's order but no payment stored yet, so the task fails and is retried
    // rather than the event being ignored (KAN-255).
    await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> failedRuns(jdbc, storedEventId(jdbc, eventId)) >= 1);
    assertThat(eventStatus(jdbc, eventId)).isEqualTo("RECEIVED");
    // No billing or card details were stored (KAN-260).
    assertThat(
            jdbc.sql(
                    """
                    select payload::text from integration_events where external_event_id = ?
                    """)
                .param(eventId)
                .query(String.class)
                .single())
        .contains("pi_unknown_")
        .doesNotContain(
            billingEmail, "\"receipt_email\"", "\"payment_method_details\"", "\"last4\"");
  }

  @Test
  void unknownRefundWebhookForAnotherRestaurantsOrder_isIgnoredAtOnce() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    Tenant other = newTenant();
    UUID otherLocation = stripeAccounts.saveLocation(other);
    UUID otherCustomer = saveUser(other, newEmail(), Role.CUSTOMER).getId();
    UUID otherOrder =
        saveOrder(
            other,
            cola ->
                OrderFixtures.customerPickupPaidOnline(otherLocation, otherCustomer, cola, "MS-2"));
    String eventId = "evt_%s".formatted(TestData.hex(24));
    String body =
        """
        {"id":"%s","object":"event","type":"refund.updated","data":{"object":\
        {"id":"re_%s","object":"refund","status":"succeeded","amount":250,"currency":"usd",\
        "payment_intent":"pi_1","charge":"ch_1",\
        "metadata":{"refundId":"%s","orderId":"%s"}}}}\
        """
            .formatted(eventId, TestData.hex(16), UUID.randomUUID(), otherOrder);

    StripeStub.deliverFrom(browser(tenant), location, body).expectStatus().isOk();

    // The refund names another restaurant's order, so this tenant can never store it: ignored
    // at once instead of retried for hours (KAN-255).
    JdbcClient jdbc = JdbcClient.create(dataSource);
    await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> "IGNORED".equals(eventStatus(jdbc, eventId)));
    assertThat(failedRuns(jdbc, storedEventId(jdbc, eventId))).isZero();
  }

  private static String eventStatus(JdbcClient jdbc, String externalId) {
    return jdbc.sql("select status from integration_events where external_event_id = ?")
        .param(externalId)
        .query(String.class)
        .optional()
        .orElse("");
  }

  private static String storedEventId(JdbcClient jdbc, String externalId) {
    return jdbc.sql("select id::text from integration_events where external_event_id = ?")
        .param(externalId)
        .query(String.class)
        .optional()
        .orElse("");
  }

  private static int failedRuns(JdbcClient jdbc, String taskInstance) {
    return jdbc.sql(
            """
            select coalesce(max(consecutive_failures), 0) from scheduled_tasks
             where task_instance = ?
            """)
        .param(taskInstance)
        .query(Integer.class)
        .single();
  }

  @Test
  void locationStillOnboarding_takesNoCardPayment_andStripeIsNotCalled() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant, false);
    String email = newEmail();
    UUID customer = saveUser(tenant, email, Role.CUSTOMER).getId();
    UUID order =
        saveOrder(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"));
    ApiSession ana = browser(tenant);
    ana.signIn(email, PASSWORD);

    ana.post(path(order), Map.of())
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PAYMENTS_NOT_CONFIGURED");
    stripeApi.verify(0, postRequestedFor(urlPathEqualTo("/v1/payment_intents")));
  }

  @Test
  void stripeTurningChargesOff_blocksCardCheckout_untilTurnedBackOn_andDisconnectingBlocksIt()
      throws MessagingException {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    final String owner = newEmail();
    saveUser(tenant, owner, Role.OWNER);
    final String manager = newEmail();
    saveUser(tenant, manager, Role.MANAGER);
    String email = newEmail();
    UUID customer = saveUser(tenant, email, Role.CUSTOMER).getId();
    final UUID order =
        saveOrder(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"));
    stubIntent();
    ApiSession ana = browser(tenant);
    ana.signIn(email, PASSWORD);
    JdbcClient jdbc = JdbcClient.create(dataSource);
    long now = Instant.now().getEpochSecond();

    StripeStub.deliverFrom(ana, location, StripeStub.accountUpdated(location, false, now + 10))
        .expectStatus()
        .isOk();
    await().atMost(Duration.ofSeconds(60)).until(() -> waitingEvents(jdbc, tenant) == 0);
    notConfigured(ana.post(path(order), Map.of()));
    // The owner is told; the email says why and that cash orders still work.
    assertThat(text(mailbox().await(PAUSED, owner)))
        .contains("Stripe has paused card payments for Main Street")
        .contains("Cash orders still go through.");

    // An older report delivered late changes nothing; a newer one turns charges back on.
    StripeStub.deliverFrom(ana, location, StripeStub.accountUpdated(location, true, now + 5))
        .expectStatus()
        .isOk();
    await().atMost(Duration.ofSeconds(60)).until(() -> waitingEvents(jdbc, tenant) == 0);
    notConfigured(ana.post(path(order), Map.of()));
    StripeStub.deliverFrom(ana, location, StripeStub.accountUpdated(location, true, now + 20))
        .expectStatus()
        .isOk();
    await().atMost(Duration.ofSeconds(60)).until(() -> waitingEvents(jdbc, tenant) == 0);
    ana.post(path(order), Map.of()).expectStatus().isOk();

    String deauthorized =
        """
        {"id":"evt_%s","object":"event","type":"account.application.deauthorized",\
        "created":%d,"data":{"object":{"id":"ca_e2e","object":"application"}}}\
        """
            .formatted(TestData.hex(24), now + 30);
    StripeStub.deliverFrom(ana, location, deauthorized).expectStatus().isOk();
    await().atMost(Duration.ofSeconds(60)).until(() -> waitingEvents(jdbc, tenant) == 0);
    UUID secondOrder =
        saveOrder(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-2"));
    notConfigured(ana.post(path(secondOrder), Map.of()));
    await().atMost(Duration.ofSeconds(20)).until(() -> stopEmails(owner) == 2);
    assertThat(stopEmails(manager)).isZero();
    assertThat(
            jdbc.sql(
                    "select disconnected_at is not null from payment_accounts where location_id ="
                        + " ?")
                .param(location)
                .query(Boolean.class)
                .single())
        .isTrue();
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

  @Test
  void signedSuccessWebhooks_markOrdersPaid_whileMismatchesAndDisputesFlagPayments() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String email = newEmail();
    UUID customer = saveUser(tenant, email, Role.CUSTOMER).getId();
    UUID paidOrder =
        saveOrder(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"));
    UUID shortOrder =
        saveOrder(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-2"));
    ApiSession ana = browser(tenant);
    ana.signIn(email, PASSWORD);
    String paidIntent = startPayment(ana, paidOrder);
    String shortIntent = startPayment(ana, shortOrder);

    String success = succeeded(tenant, location, paidOrder, paidIntent, 250);
    StripeStub.deliverFrom(ana, location, success).expectStatus().isOk();
    stubRefund(shortIntent);
    String underpaid = succeeded(tenant, location, shortOrder, shortIntent, 249);
    StripeStub.deliverFrom(ana, location, underpaid).expectStatus().isOk();
    JdbcClient jdbc = JdbcClient.create(dataSource);
    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> {
          assertThat(paymentStatus(jdbc, paidOrder)).isEqualTo("PAID");
          assertThat(flag(jdbc, shortIntent)).contains("amount paid differs");
        });

    String dispute = disputed(paidIntent);
    StripeStub.deliverFrom(ana, location, dispute).expectStatus().isOk();

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(flag(jdbc, paidIntent)).contains("disputed"));
    assertThat(paymentStatus(jdbc, shortOrder)).isEqualTo("PENDING");
    awaitRefund(shortIntent);
  }

  @Test
  void secondPaymentForPaidOrder_goesBackToItsCard_andTheOrdersOwnPaymentCanStillBeRefunded() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID order =
        saveOrder(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"));
    String first = "pi_" + TestData.hex(24);
    String second = "pi_" + TestData.hex(24);
    stripeOrders.paid(tenant, order, first);
    stripeOrders.started(tenant, order, second, PaymentStatus.REQUIRES_PAYMENT_METHOD, 2);
    stubRefund(second);
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);

    String event = succeeded(tenant, location, order, second, 250);
    StripeStub.deliverFrom(owner, location, event).expectStatus().isOk();
    StripeStub.deliverFrom(owner, location, event).expectStatus().isOk();

    JdbcClient jdbc = JdbcClient.create(dataSource);
    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() ->
            assertThat(
                    jdbc.sql("select kind || ' ' || status from refunds where order_id = ?")
                        .param(order)
                        .query(String.class)
                        .list())
                .containsExactly("DIFFERENCE SUCCEEDED"));
    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/refunds"))
            .withRequestBody(containing("payment_intent=" + second)));
    assertThat(flag(jdbc, second)).startsWith("The order was paid already");
    assertThat(paymentStatus(jdbc, order)).isEqualTo("PAID");

    stubRefund(first);
    owner
        .send(
            HttpMethod.POST,
            "/api/v1/orders/%s/refunds".formatted(order),
            Map.of("kind", "FULL", "reason", "Wrong dish"),
            headers -> headers.set("Idempotency-Key", "key-1"))
        .expectStatus()
        .isAccepted();
    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(paymentStatus(jdbc, order)).isEqualTo("REFUNDED"));
    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/refunds"))
            .withRequestBody(containing("payment_intent=" + first)));
  }

  private void stubRefund(String intentId) {
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/refunds"))
            .withRequestBody(containing("payment_intent=" + intentId))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"id":"re_%s","object":"refund","amount":250,"status":"succeeded"}\
                        """
                            .formatted(TestData.hex(24)))));
  }

  /** Waits until the money went back, so that no later test sees the request. */
  private void awaitRefund(String intentId) {
    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() ->
            stripeApi.verify(
                1,
                postRequestedFor(urlPathEqualTo("/v1/refunds"))
                    .withRequestBody(containing("payment_intent=" + intentId))));
  }

  @Test
  void flaggedPayments_areListedForStaff_andCanBeResolved() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String email = newEmail();
    UUID customer = saveUser(tenant, email, Role.CUSTOMER).getId();
    UUID order =
        saveOrder(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"));
    ApiSession ana = browser(tenant);
    ana.signIn(email, PASSWORD);
    String intent = startPayment(ana, order);
    stubRefund(intent);
    String underpaid = succeeded(tenant, location, order, intent, 249);
    StripeStub.deliverFrom(ana, location, underpaid).expectStatus().isOk();
    JdbcClient jdbc = JdbcClient.create(dataSource);
    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(flag(jdbc, intent)).contains("amount paid differs"));
    awaitRefund(intent);
    String paymentId =
        jdbc.sql("select id::text from payments where external_id = ?")
            .param(intent)
            .query(String.class)
            .single();

    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    owner
        .get("/api/v1/payments/flagged")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].paymentId")
        .isEqualTo(paymentId)
        .jsonPath("$.content[0].flagReason")
        .value(reason -> assertThat((String) reason).contains("amount paid differs"));
    ana.get("/api/v1/payments/flagged").expectStatus().isForbidden();

    // Managers see only their own locations' flags (KAN-257): one at another location of the same
    // restaurant gets an empty queue and a 404, one at this location sees the flag.
    UUID elsewhere = stripeAccounts.saveLocation(tenant);
    ApiSession farManager = manager(tenant, jdbc, elsewhere);
    farManager
        .get("/api/v1/payments/flagged")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(0);
    farManager
        .post(
            "/api/v1/payments/%s/flag-resolution".formatted(paymentId),
            Map.of("resolution", "Not my location"))
        .expectStatus()
        .isNotFound();
    manager(tenant, jdbc, location)
        .get("/api/v1/payments/flagged")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content[0].paymentId")
        .isEqualTo(paymentId);

    // Another restaurant's owner sees neither the queue entry nor the payment (cross-tenant),
    // while the flag is still open, so the 404 is the tenant boundary, not the resolution.
    Tenant other = newTenant();
    String otherOwnerEmail = newEmail();
    saveUser(other, otherOwnerEmail, Role.OWNER);
    ApiSession stranger = browser(other);
    stranger.signIn(otherOwnerEmail, PASSWORD);
    stranger
        .get("/api/v1/payments/flagged")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(0);
    stranger
        .post(
            "/api/v1/payments/%s/flag-resolution".formatted(paymentId),
            Map.of("resolution", "Not mine"))
        .expectStatus()
        .isNotFound();

    owner
        .post(
            "/api/v1/payments/%s/flag-resolution".formatted(paymentId),
            Map.of("resolution", "Refunded the customer"))
        .expectStatus()
        .isOk();
    owner
        .get("/api/v1/payments/flagged")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(0);
  }

  private ApiSession manager(Tenant tenant, JdbcClient jdbc, UUID location) {
    String email = newEmail();
    UUID id = saveUser(tenant, email, Role.MANAGER).getId();
    TestStaff.assign(jdbc, tenant.getId(), id, location);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  @Test
  void misroutedRepeatedAndLateWebhooks_changeNothing_andOtherRestaurantsSeeNoOrder() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String email = newEmail();
    UUID customer = saveUser(tenant, email, Role.CUSTOMER).getId();
    UUID order =
        saveOrder(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"));
    ApiSession ana = browser(tenant);
    ana.signIn(email, PASSWORD);
    String intent = startPayment(ana, order);

    String success = succeeded(tenant, location, order, intent, 250);
    Tenant otherRestaurant = newTenant();
    UUID otherLocation = stripeAccounts.saveLocation(otherRestaurant);
    StripeStub.deliverFrom(browser(otherRestaurant), otherLocation, success).expectStatus().isOk();
    JdbcClient jdbc = JdbcClient.create(dataSource);
    // Another restaurant's order, so it can never match there and is ignored at once rather
    // than retried (KAN-255); it changes nothing there.
    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() ->
            assertThat(
                    jdbc.sql("select status from integration_events where tenant_id = ?")
                        .param(otherRestaurant.getId())
                        .query(String.class)
                        .single())
                .isEqualTo("IGNORED"));
    assertThat(paymentStatus(jdbc, order)).isEqualTo("PENDING");

    String lateFailure = failed(intent);
    for (String event : new String[] {success, success, lateFailure}) {
      StripeStub.deliverFrom(ana, location, event).expectStatus().isOk();
    }

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> {
          assertThat(waitingEvents(jdbc, tenant)).isZero();
          assertThat(paymentStatus(jdbc, order)).isEqualTo("PAID");
        });
    assertThat(
            jdbc.sql("select status from payments where external_id = ?")
                .param(intent)
                .query(String.class)
                .single())
        .isEqualTo("SUCCEEDED");
    assertThat(
            jdbc.sql("select count(*) from integration_events where tenant_id = ?")
                .param(tenant.getId())
                .query(Long.class)
                .single())
        .isEqualTo(2);

    String otherEmail = newEmail();
    saveUser(otherRestaurant, otherEmail, Role.CUSTOMER);
    ApiSession stranger = browser(otherRestaurant);
    stranger.signIn(otherEmail, PASSWORD);
    stranger.post(path(order), Map.of()).expectStatus().isNotFound();
  }

  @Test
  void autoAcceptedOrders_waitWhileUnpaidOrUncertain_andAreAcceptedOnceWhenPaid() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String email = newEmail();
    UUID customer = saveUser(tenant, email, Role.CUSTOMER).getId();
    UUID paidOrder = saveOrder(tenant, cola -> autoAccepted(location, customer, cola, "MS-1"));
    UUID shortOrder = saveOrder(tenant, cola -> autoAccepted(location, customer, cola, "MS-2"));
    UUID leftToStaff =
        saveOrder(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-3"));
    ApiSession ana = browser(tenant);
    ana.signIn(email, PASSWORD);
    String paidIntent = startPayment(ana, paidOrder);
    String shortIntent = startPayment(ana, shortOrder);
    stubRefund(shortIntent);
    final String staffIntent = startPayment(ana, leftToStaff);
    JdbcClient jdbc = JdbcClient.create(dataSource);

    // A failed payment and one that does not match the order accept nothing (BR-023).
    StripeStub.deliverFrom(ana, location, failed(paidIntent)).expectStatus().isOk();
    StripeStub.deliverFrom(ana, location, succeeded(tenant, location, shortOrder, shortIntent, 249))
        .expectStatus()
        .isOk();
    await().atMost(Duration.ofSeconds(60)).until(() -> waitingEvents(jdbc, tenant) == 0);
    assertThat(flag(jdbc, shortIntent)).contains("amount paid differs");
    awaitRefund(shortIntent);
    assertThat(orderStatus(ana, paidOrder)).isEqualTo("PENDING");
    assertThat(orderStatus(ana, shortOrder)).isEqualTo("PENDING");

    // The same payment reported by two separate events, each delivered twice.
    String first = succeeded(tenant, location, paidOrder, paidIntent, 250);
    String second = succeeded(tenant, location, paidOrder, paidIntent, 250);
    String staff = succeeded(tenant, location, leftToStaff, staffIntent, 250);
    for (String event : new String[] {first, first, second, second, staff}) {
      StripeStub.deliverFrom(ana, location, event).expectStatus().isOk();
    }
    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> {
          assertThat(waitingEvents(jdbc, tenant)).isZero();
          assertThat(paymentStatus(jdbc, paidOrder)).isEqualTo("PAID");
          assertThat(paymentStatus(jdbc, leftToStaff)).isEqualTo("PAID");
        });
    assertThat(orderStatus(ana, paidOrder)).isEqualTo("CONFIRMED");
    assertThat(orderStatus(ana, leftToStaff)).isEqualTo("PENDING");
    assertThat(
            jdbc.sql("select count(*) from order_status_history where order_id = ?")
                .param(paidOrder)
                .query(Long.class)
                .single())
        .isEqualTo(1);
  }

  private static NewOrder autoAccepted(UUID location, UUID customer, UUID cola, String number) {
    return OrderFixtures.autoAccepted(
        OrderFixtures.customerPickupPaidOnline(location, customer, cola, number));
  }

  private static String orderStatus(ApiSession session, UUID order) {
    return JsonMapper.shared()
        .readTree(
            session
                .get("/api/v1/orders/%s".formatted(order))
                .expectStatus()
                .isOk()
                .expectBody()
                .returnResult()
                .getResponseBody())
        .get("status")
        .asString();
  }

  private String startPayment(ApiSession session, UUID order) {
    String intentId = stubIntent();
    session.post(path(order), Map.of()).expectStatus().isOk();
    return intentId;
  }

  private static String succeeded(
      Tenant tenant, UUID location, UUID order, String intentId, long amount) {
    return event(
        "payment_intent.succeeded",
        """
        {"id":"%s","object":"payment_intent","amount":%d,"currency":"usd","status":"succeeded",\
        "metadata":{"tenantId":"%s","orderId":"%s","locationId":"%s"}}\
        """
            .formatted(intentId, amount, tenant.getId(), order, location));
  }

  private static String failed(String intentId) {
    return event(
        "payment_intent.payment_failed",
        """
        {"id":"%s","object":"payment_intent","amount":250,"currency":"usd",\
        "status":"requires_payment_method","metadata":{}}\
        """
            .formatted(intentId));
  }

  private long stopEmails(String recipient) throws MessagingException {
    long count = 0;
    for (MimeMessage message : smtp.getReceivedMessages()) {
      if ((PAUSED.equals(message.getSubject()) || DISCONNECTED.equals(message.getSubject()))
          && recipient.equals(message.getRecipients(Message.RecipientType.TO)[0].toString())) {
        count++;
      }
    }
    return count;
  }

  private static long waitingEvents(JdbcClient jdbc, Tenant tenant) {
    return jdbc.sql(
            "select count(*) from integration_events where tenant_id = ? and status = 'RECEIVED'")
        .param(tenant.getId())
        .query(Long.class)
        .single();
  }

  private static void notConfigured(ResponseSpec response) {
    response
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PAYMENTS_NOT_CONFIGURED");
  }

  private static String disputed(String intentId) {
    return event(
        "charge.dispute.created",
        """
        {"id":"dp_%s","object":"dispute","payment_intent":"%s","charge":"ch_%s",\
        "amount":250,"currency":"usd","reason":"fraudulent","status":"needs_response"}\
        """
            .formatted(TestData.hex(24), intentId, TestData.hex(24)));
  }

  private static String event(String type, String object) {
    String event =
        """
        {"id":"evt_%s","object":"event","type":"%s","data":{"object":%s}}\
        """;
    return event.formatted(TestData.hex(24), type, object);
  }

  private static String paymentStatus(JdbcClient jdbc, UUID order) {
    return jdbc.sql("select payment_status from orders where id = ?")
        .param(order)
        .query(String.class)
        .single();
  }

  private static String flag(JdbcClient jdbc, String intentId) {
    return jdbc.sql("select coalesce(flag_reason, '') from payments where external_id = ?")
        .param(intentId)
        .query(String.class)
        .single();
  }

  private UUID saveOrder(Tenant tenant, Function<UUID, NewOrder> order) {
    return stripeOrders.save(tenant, order);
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

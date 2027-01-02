package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestStaff;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Refunding a card-paid order over real HTTP (KAN-117), with Stripe's API stubbed: an owner
 * previews and asks for a refund, a retry with the same key is answered from the first request,
 * what is pending counts as given back, and the refund is sent to Stripe once with its own key.
 * Stripe's answer and its refund webhooks settle the refund and the order (KAN-118).
 */
class RefundE2eIT extends ApiE2eTest {

  private static final Map<String, String> FULL = Map.of("kind", "FULL", "reason", "Cold food");

  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private DataSource dataSource;

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void owner_refundsOnce_andRetriesGetTheFirstAnswer() {
    Tenant tenant = newTenant();
    UUID order = paidOrder(tenant);
    stubRefund("pending");
    ApiSession owner = signedIn(tenant, Role.OWNER);

    owner
        .post(quotePath(order), Map.of("kind", "FULL"))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.amount")
        .isEqualTo("2.50")
        .jsonPath("$.paidBackInFull")
        .isEqualTo(true)
        .jsonPath("$.needsOwner")
        .isEqualTo(false);

    JsonNode first =
        JsonMapper.shared()
            .readTree(
                refund(owner, order, "key-1", FULL)
                    .expectStatus()
                    .isAccepted()
                    .expectBody()
                    .returnResult()
                    .getResponseBody());
    String refundId = first.get("id").asString();
    assertThat(first.get("status").asString()).isEqualTo("PENDING");
    assertThat(first.get("amount").asString()).isEqualTo("2.50");
    refund(owner, order, "key-1", FULL)
        .expectStatus()
        .isAccepted()
        .expectHeader()
        .valueEquals("Idempotent-Replayed", "true")
        .expectBody()
        .jsonPath("$.id")
        .isEqualTo(refundId);
    refund(owner, order, "key-2", FULL)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("REFUND_ALREADY_REFUNDED");
    owner
        .get(path(order))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.pending")
        .isEqualTo("2.50")
        .jsonPath("$.remaining")
        .isEqualTo("0.00")
        .jsonPath("$.refunds.length()")
        .isEqualTo(1);

    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() ->
            stripeApi.verify(
                1,
                postRequestedFor(urlPathEqualTo("/v1/refunds"))
                    .withHeader("Idempotency-Key", equalTo("refund-%s".formatted(refundId)))
                    .withHeader("Stripe-Account", matching("acct_\\w+"))));
  }

  @Test
  void aLaterUnpaidAttempt_doesNotHideThePaymentFromThePreview() {
    Tenant tenant = newTenant();
    UUID order = paidOrder(tenant);
    stripeOrders.started(
        tenant, order, "pi_%s".formatted(TestData.hex(24)), PaymentStatus.CANCELED, 2);

    signedIn(tenant, Role.OWNER)
        .post(quotePath(order), Map.of("kind", "FULL"))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.amount")
        .isEqualTo("2.50");
  }

  @Test
  void stripesSuccess_isRecordedOnTheOrderOnce() {
    Tenant tenant = newTenant();
    UUID order = paidOrder(tenant);
    stubRefund("succeeded");
    ApiSession owner = signedIn(tenant, Role.OWNER);

    refund(owner, order, "key-1", FULL).expectStatus().isAccepted();

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(paymentStatus(order)).isEqualTo("REFUNDED"));
    owner
        .get(path(order))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.refunded")
        .isEqualTo("2.50")
        .jsonPath("$.pending")
        .isEqualTo("0.00")
        .jsonPath("$.refunds[0].status")
        .isEqualTo("SUCCEEDED");
  }

  @Test
  void refundFailedWebhooks_giveTheMoneyBackToRefund() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    final UUID order = paidOrder(tenant, location);
    String stripeRefund = stubRefund("pending");
    ApiSession owner = signedIn(tenant, Role.OWNER);
    String refundId =
        JsonMapper.shared()
            .readTree(
                refund(owner, order, "key-1", FULL)
                    .expectStatus()
                    .isAccepted()
                    .expectBody()
                    .returnResult()
                    .getResponseBody())
            .get("id")
            .asString();
    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> stripeApi.verify(1, postRequestedFor(urlPathEqualTo("/v1/refunds"))));

    String failed =
        """
        {"id":"evt_%s","object":"event","type":"refund.failed","data":{"object":\
        {"id":"%s","object":"refund","status":"failed","payment_intent":"%s","charge":"ch_1",\
        "amount":250,"currency":"usd",\
        "failure_reason":"expired_or_canceled_card","metadata":{"refundId":"%s"}}}}\
        """
            .formatted(TestData.hex(24), stripeRefund, intentOf(order), refundId);
    StripeStub.deliverFrom(browser(tenant), location, failed).expectStatus().isOk();

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() ->
            owner
                .get(path(order))
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.refunds[0].status")
                .isEqualTo("FAILED")
                .jsonPath("$.refunds[0].failureReason")
                .isEqualTo("expired_or_canceled_card")
                .jsonPath("$.remaining")
                .isEqualTo("2.50"));
    assertThat(paymentStatus(order)).isEqualTo("PAID");
  }

  /** A refund Stripe will never take fails at once, and staff see its payment (KAN-334). */
  @Test
  void aRefundStripeRefusesForGood_fails_freesTheMoney_andFlagsThePayment() {
    Tenant tenant = newTenant();
    UUID order = paidOrder(tenant);
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/refunds"))
            .willReturn(
                aResponse()
                    .withStatus(400)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"error":{"type":"invalid_request_error","code":"charge_disputed",\
                        "message":"This charge has been charged back."}}\
                        """)));
    ApiSession owner = signedIn(tenant, Role.OWNER);

    refund(owner, order, "key-1", FULL).expectStatus().isAccepted();

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() ->
            owner
                .get(path(order))
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.refunds[0].status")
                .isEqualTo("FAILED")
                .jsonPath("$.refunds[0].failureReason")
                .isEqualTo("charge_disputed")
                .jsonPath("$.pending")
                .isEqualTo("0.00")
                .jsonPath("$.remaining")
                .isEqualTo("2.50"));
    owner
        .get("/api/v1/payments/flagged")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$..flagReason")
        .value(reasons -> assertThat(reasons.toString()).contains("2.50 USD", "dispute is open"));
    stripeApi.verify(1, postRequestedFor(urlPathEqualTo("/v1/refunds")));
  }

  /** The refund's id in another refund's metadata settles nothing (KAN-334). */
  @Test
  void aRefundEventForAnotherPayment_leavesTheRefundPending() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID order = paidOrder(tenant, location);
    stubRefund("pending");
    ApiSession owner = signedIn(tenant, Role.OWNER);
    String refundId =
        JsonMapper.shared()
            .readTree(
                refund(owner, order, "key-1", FULL)
                    .expectStatus()
                    .isAccepted()
                    .expectBody()
                    .returnResult()
                    .getResponseBody())
            .get("id")
            .asString();

    StripeStub.deliverFrom(
            browser(tenant),
            location,
            """
            {"id":"evt_%s","object":"event","type":"refund.updated","data":{"object":\
            {"id":"re_%s","object":"refund","status":"succeeded","payment_intent":"pi_%s",\
            "charge":"ch_1","amount":250,"currency":"usd",\
            "metadata":{"refundId":"%s","orderId":"%s"}}}}\
            """
                .formatted(TestData.hex(24), TestData.hex(24), TestData.hex(24), refundId, order))
        .expectStatus()
        .isOk();

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() ->
            assertThat(
                    JdbcClient.create(dataSource)
                        .sql("select status from integration_events where tenant_id = ?")
                        .param(tenant.getId())
                        .query(String.class)
                        .single())
                .isEqualTo("IGNORED"));
    assertThat(paymentStatus(order)).isEqualTo("PAID");
    owner
        .get(path(order))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.refunds[0].status")
        .isEqualTo("PENDING");
  }

  /** Stripe answers a refund request with a new refund in this status; returns its id. */
  private String stubRefund(String status) {
    // Stripe refund ids are unique, and the refunds table holds each one once.
    String id = "re_%s".formatted(TestData.hex(24));
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/refunds"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"id":"%s","object":"refund","amount":250,"status":"%s"}\
                        """
                            .formatted(id, status))));
    return id;
  }

  private String intentOf(UUID order) {
    return JdbcClient.create(dataSource)
        .sql("select external_id from payments where order_id = ?")
        .param(order)
        .query(String.class)
        .single();
  }

  private String paymentStatus(UUID order) {
    return JdbcClient.create(dataSource)
        .sql("select payment_status from orders where id = ?")
        .param(order)
        .query(String.class)
        .single();
  }

  @Test
  void managerSplitRefunds_hitTheCumulativeLimit() {
    // The test limit is 2.00 and the order is 2.50 (KAN-254): one 1.20 refund fits, a second
    // 1.20 split is within what is left but over the cumulative limit.
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    final UUID order = paidOrder(tenant, location);
    stubRefund("pending");
    String email = newEmail();
    UUID managerId = saveUser(tenant, email, Role.MANAGER).getId();
    TestStaff.assign(JdbcClient.create(dataSource), tenant.getId(), managerId, location);
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);
    Map<String, String> amount = Map.of("kind", "AMOUNT", "amount", "1.20", "reason", "Cold");

    refund(manager, order, "key-1", amount).expectStatus().isAccepted();
    manager
        .post(quotePath(order), Map.of("kind", "AMOUNT", "amount", "1.20"))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.needsOwner")
        .isEqualTo(true);
    refund(manager, order, "key-2", amount)
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("REFUND_NEEDS_OWNER");
  }

  @Test
  void managersDailyLimit_spansTheirOrders_butNotFailedOrEarlierRefunds() {
    // Limit 2.00 (KAN-254): 1.20 on one order and 1.20 on another pass it within one UTC day.
    startAwayFromUtcMidnight();
    Tenant tenant = newTenant();
    UUID first = stripeAccounts.saveLocation(tenant);
    UUID second = stripeAccounts.saveLocation(tenant);
    final UUID firstOrder = paidOrder(tenant, first);
    final UUID secondOrder = paidOrder(tenant, second);
    stubRefund("pending");
    String email = newEmail();
    UUID managerId = saveUser(tenant, email, Role.MANAGER).getId();
    JdbcClient jdbc = JdbcClient.create(dataSource);
    TestStaff.assign(jdbc, tenant.getId(), managerId, first);
    TestStaff.assign(jdbc, tenant.getId(), managerId, second);
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);
    Map<String, String> amount = Map.of("kind", "AMOUNT", "amount", "1.20", "reason", "Cold");

    refund(manager, firstOrder, "key-1", amount).expectStatus().isAccepted();
    assertNeedsOwner(manager, secondOrder, true);
    // It goes to Stripe right away, and what came back is kept before the test changes the row.
    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() ->
            assertThat(
                    jdbc.sql(
                            """
                            select count(*) from refunds
                             where order_id = ? and external_id is not null
                            """)
                        .param(firstOrder)
                        .query(Long.class)
                        .single())
                .isOne());

    // A refund that failed gave nothing back, so it no longer counts.
    jdbc.sql("update refunds set status = 'FAILED' where order_id = ?").param(firstOrder).update();
    assertNeedsOwner(manager, secondOrder, false);

    // Nor does yesterday's, though it is still pending.
    jdbc.sql(
            """
            update refunds set status = 'PENDING', created_at = created_at - interval '1' day
            where order_id = ?
            """)
        .param(firstOrder)
        .update();
    assertNeedsOwner(manager, secondOrder, false);
    refund(manager, secondOrder, "key-2", amount).expectStatus().isAccepted();
  }

  /** The guest had the food, so the money that goes back is the manager's decision. */
  @Test
  void cancellingOrdersThatGuestsGot_countsInTheManagersDailyLimit() {
    startAwayFromUtcMidnight();
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    final UUID whole = handedOverOnce(tenant, paidOrder(tenant, location, "MS-1"));
    final UUID mostlyRefunded = handedOverOnce(tenant, paidOrder(tenant, location, "MS-2"));
    final UUID another = paidOrder(tenant, location, "MS-3");
    stubRefund("pending");
    final ApiSession owner = signedIn(tenant, Role.OWNER);
    String email = newEmail();
    UUID managerId = saveUser(tenant, email, Role.MANAGER).getId();
    TestStaff.assign(JdbcClient.create(dataSource), tenant.getId(), managerId, location);
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);

    // 2.50 is above the 2.00 that a manager may give back.
    cancel(manager, whole)
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("REFUND_NEEDS_OWNER");
    cancel(owner, whole).expectStatus().isOk();

    refund(
            owner,
            mostlyRefunded,
            "key-1",
            Map.of("kind", "AMOUNT", "amount", "1.50", "reason", "Cold"))
        .expectStatus()
        .isAccepted();
    cancel(manager, mostlyRefunded).expectStatus().isOk();
    // The 1.00 that was left counts, so 1.20 more is too much for today.
    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertNeedsOwner(manager, another, true));
  }

  private UUID handedOverOnce(Tenant tenant, UUID order) {
    JdbcClient.create(dataSource)
        .sql(
            """
            insert into order_status_history
             (id, tenant_id, order_id, from_status, to_status, changed_at)
            values (gen_random_uuid(), ?, ?, 'READY_FOR_PICKUP', 'PICKED_UP', now())
            """)
        .params(tenant.getId(), order)
        .update();
    return order;
  }

  private static ResponseSpec cancel(ApiSession session, UUID order) {
    return session.send(
        HttpMethod.PATCH,
        "/api/v1/orders/%s/status".formatted(order),
        Map.of("status", "CANCELLED", "reason", "Guest brought it back"),
        headers -> headers.set("If-Match", "*"));
  }

  /**
   * The daily limit counts the current UTC day, read from the system clock the app uses. A run that
   * starts in the last minute of the day waits for the next one, so every refund it makes and
   * checks falls in the same day.
   */
  private static void startAwayFromUtcMidnight() {
    Instant now = Instant.now();
    Instant midnight = now.truncatedTo(ChronoUnit.DAYS).plus(1, ChronoUnit.DAYS);
    Duration left = Duration.between(now, midnight);
    if (left.compareTo(Duration.ofMinutes(1)) < 0) {
      LockSupport.parkNanos(left.plusSeconds(1).toNanos());
    }
  }

  private static void assertNeedsOwner(ApiSession session, UUID order, boolean needsOwner) {
    session
        .post(quotePath(order), Map.of("kind", "AMOUNT", "amount", "1.20"))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.needsOwner")
        .isEqualTo(needsOwner);
  }

  @Test
  void moreThanTwoHundredPendingRefunds_stillCountAgainstWhatIsLeft() {
    Tenant tenant = newTenant();
    UUID order = paidOrder(tenant);
    String email = newEmail();
    UUID ownerId = saveUser(tenant, email, Role.OWNER).getId();
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    JdbcClient jdbc = JdbcClient.create(dataSource);
    UUID paymentId =
        jdbc.sql("select id from payments where order_id = ?")
            .param(order)
            .query(UUID.class)
            .single();
    UUID locationId =
        jdbc.sql("select location_id from orders where id = ?")
            .param(order)
            .query(UUID.class)
            .single();
    // 201 pending refunds of 0.01 against a 2.50 order (KAN-259).
    for (int i = 0; i < 201; i++) {
      jdbc.sql(
              """
              insert into refunds (id, tenant_id, order_id, payment_id, location_id, kind, amount,
                currency, paid_back_in_full, reason, status, requested_by)
              values (?, ?, ?, ?, ?, 'AMOUNT', 0.01, 'USD', false, 'Split', 'PENDING', ?)
              """)
          .params(UUID.randomUUID(), tenant.getId(), order, paymentId, locationId, ownerId)
          .update();
    }

    owner
        .get(path(order))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.pending")
        .isEqualTo("2.01")
        .jsonPath("$.remaining")
        .isEqualTo("0.49");
    owner
        .post(quotePath(order), Map.of("kind", "AMOUNT", "amount", "0.50"))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("REFUND_EXCEEDS_REMAINING");
  }

  @Test
  void twoRestaurantsSharingOneStripeAccount_canHoldTheSameExternalIdentifiers() {
    // The same PaymentIntent and refund ids under two tenants (KAN-273): neither insert clashes,
    // and each restaurant sees only its own refund.
    String intent = "pi_shared_%s".formatted(TestData.hex(16));
    String externalRefund = "re_shared_%s".formatted(TestData.hex(16));
    JdbcClient jdbc = JdbcClient.create(dataSource);
    for (int restaurant = 0; restaurant < 2; restaurant++) {
      Tenant tenant = newTenant();
      UUID location = stripeAccounts.saveLocation(tenant);
      UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
      UUID order =
          stripeOrders.save(
              tenant,
              cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"));
      stripeOrders.paid(tenant, order, intent);
      String email = newEmail();
      UUID ownerId = saveUser(tenant, email, Role.OWNER).getId();
      UUID paymentId =
          jdbc.sql("select id from payments where order_id = ?")
              .param(order)
              .query(UUID.class)
              .single();
      jdbc.sql(
              """
              insert into refunds (id, tenant_id, order_id, payment_id, location_id, kind, amount,
                currency, paid_back_in_full, reason, status, external_id, requested_by)
              values (?, ?, ?, ?, ?, 'AMOUNT', 0.01, 'USD', false, 'Shared', 'PENDING', ?, ?)
              """)
          .params(
              UUID.randomUUID(),
              tenant.getId(),
              order,
              paymentId,
              location,
              externalRefund,
              ownerId)
          .update();

      ApiSession owner = browser(tenant);
      owner.signIn(email, PASSWORD);
      owner
          .get(path(order))
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.refunds.length()")
          .isEqualTo(1)
          .jsonPath("$.pending")
          .isEqualTo("0.01");
    }
    assertThat(
            jdbc.sql("select count(*) from payments where external_id = ?")
                .param(intent)
                .query(Long.class)
                .single())
        .isEqualTo(2);
    assertThat(
            jdbc.sql("select count(*) from refunds where external_id = ?")
                .param(externalRefund)
                .query(Long.class)
                .single())
        .isEqualTo(2);
  }

  @Test
  void requests_needReasonsAndKeys() {
    Tenant tenant = newTenant();
    UUID order = paidOrder(tenant);
    ApiSession owner = signedIn(tenant, Role.OWNER);

    refund(owner, order, "key-1", Map.of("kind", "FULL"))
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("VALIDATION_FAILED");
    owner
        .post(path(order), FULL)
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("IDEMPOTENCY_KEY_INVALID");
  }

  @Test
  void otherRestaurants_cannotSeeOrRefundTheOrder() {
    UUID order = paidOrder(newTenant());
    ApiSession stranger = signedIn(newTenant(), Role.OWNER);

    stranger.post(quotePath(order), Map.of("kind", "FULL")).expectStatus().isNotFound();
    refund(stranger, order, "key-1", FULL).expectStatus().isNotFound();
    stranger.get(path(order)).expectStatus().isNotFound();
    stripeApi.verify(
        0,
        postRequestedFor(urlPathEqualTo("/v1/refunds"))
            .withRequestBody(containing("payment_intent=" + intentOf(order))));
  }

  @Test
  void managersElsewhere_seeNoOrder_andStaffAreRefused() {
    Tenant tenant = newTenant();
    UUID order = paidOrder(tenant);

    signedIn(tenant, Role.MANAGER)
        .post(quotePath(order), Map.of("kind", "FULL"))
        .expectStatus()
        .isNotFound();
    signedIn(tenant, Role.STAFF).get(path(order)).expectStatus().isForbidden();
  }

  private UUID paidOrder(Tenant tenant) {
    return paidOrder(tenant, stripeAccounts.saveLocation(tenant));
  }

  private UUID paidOrder(Tenant tenant, UUID location) {
    return paidOrder(tenant, location, "MS-1");
  }

  private UUID paidOrder(Tenant tenant, UUID location, String number) {
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID order =
        stripeOrders.save(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, number));
    stripeOrders.paid(tenant, order, "pi_%s".formatted(TestData.hex(24)));
    return order;
  }

  private ApiSession signedIn(Tenant tenant, Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static ResponseSpec refund(
      ApiSession session, UUID order, String key, Map<String, String> body) {
    return session.send(
        HttpMethod.POST, path(order), body, headers -> headers.set("Idempotency-Key", key));
  }

  private static String path(UUID order) {
    return "/api/v1/orders/%s/refunds".formatted(order);
  }

  private static String quotePath(UUID order) {
    return "/api/v1/orders/%s/refunds/quote".formatted(order);
  }
}

package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.application.OrderStatuses;
import dev.manish.dishpatch.order.application.OrderStatuses.Why;
import dev.manish.dishpatch.payment.application.CancelledOrderPayments;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestStaff;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Cancelling a card order (KAN-253), with Stripe's API stubbed. Cancelling before the customer pays
 * cancels the PaymentIntent, so it can no longer be paid; cancelling a paid order gives the money
 * back in full through the refund pipeline; and a payment confirmed while the order is being
 * cancelled is given back once. Staff can't cancel a paid order, because that refunds it in full
 * (KAN-167). Where the timing matters, the cancellation itself goes through the order service, and
 * everything around it over real HTTP and webhooks.
 */
class CancelledOrderPaymentE2eIT extends ApiE2eTest {

  private static final Duration WAIT = Duration.ofSeconds(60);

  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private OrderStatuses statuses;
  @Autowired private CancelledOrderPayments cancelledOrders;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void cancelBeforePaying_cancelsTheIntent_soTheOrderCanNoLongerBePaid() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String email = newEmail();
    UUID customer = saveUser(tenant, email, Role.CUSTOMER).getId();
    UUID order = order(tenant, location, customer);
    String intent = intentId();
    stripeOrders.started(tenant, order, intent, PaymentStatus.REQUIRES_PAYMENT_METHOD);
    stubIntent(tenant, location, order, intent, "requires_payment_method");

    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status ->
                statuses.cancelByCustomer(order, customer, version(0), "Changed my mind")));

    await()
        .atMost(WAIT)
        .untilAsserted(() -> assertThat(paymentStatus(intent)).isEqualTo("CANCELED"));
    stripeApi.verify(1, postRequestedFor(urlPathEqualTo(cancelPath(intent))));
    stripeApi.verify(
        0,
        postRequestedFor(urlPathEqualTo("/v1/refunds"))
            .withRequestBody(containing("payment_intent=" + intent)));
    ApiSession ana = browser(tenant);
    ana.signIn(email, PASSWORD);
    ana.post("/api/v1/orders/%s/payment".formatted(order), Map.of())
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PAYMENT_NOT_NEEDED");
  }

  @Test
  void cancelAfterPaying_givesTheMoneyBackInFull_once() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID order = order(tenant, location, customer);
    String intent = intentId();
    stripeOrders.paid(tenant, order, intent);
    stubRefund();
    String ownerEmail = newEmail();
    UUID owner = saveUser(tenant, ownerEmail, Role.OWNER).getId();

    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status ->
                statuses.changeByStaff(
                    order,
                    OrderStatus.CANCELLED,
                    version(1),
                    new Why("Kitchen closed early", Optional.empty()),
                    StaffMember.owner(owner))));

    await()
        .atMost(WAIT)
        .untilAsserted(() -> assertThat(orderPaymentStatus(order)).isEqualTo("REFUNDED"));
    // Running the follow-up again asks for nothing more.
    assertThat(TwoTenants.as(tenant, () -> cancelledOrders.settle(order))).isEmpty();
    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/refunds"))
            .withRequestBody(containing("payment_intent=" + intent)));
    ApiSession session = browser(tenant);
    session.signIn(ownerEmail, PASSWORD);
    session
        .get("/api/v1/orders/%s/refunds".formatted(order))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.refunds.length()")
        .isEqualTo(1)
        .jsonPath("$.refunds[0].kind")
        .isEqualTo("FULL")
        .jsonPath("$.refunds[0].amount")
        .isEqualTo("2.50")
        .jsonPath("$.refunds[0].requestedBy")
        .isEqualTo(owner.toString())
        .jsonPath("$.remaining")
        .isEqualTo("0.00");
  }

  @Test
  void cancellingPaidOrder_takesManager_whileStaffStillCancelCashOrders() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID paid = order(tenant, location, customer);
    stripeOrders.paid(tenant, paid, intentId());
    UUID cash =
        stripeOrders.save(
            tenant, cola -> OrderFixtures.customerDelivery(location, customer, cola, "MS-2"));
    stubRefund();
    ApiSession staff = worker(tenant, location, Role.STAFF);

    cancel(staff, paid, 1)
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("ORDER_CANCEL_NEEDS_MANAGER");
    cancel(staff, cash, 0).expectStatus().isOk();
    assertThat(refunds(paid)).isZero();
    // An order nobody can cancel any more says so, instead of sending staff to a manager.
    UUID collected =
        stripeOrders.save(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-3"));
    stripeOrders.paid(tenant, collected, intentId());
    JdbcClient.create(dataSource)
        .sql("update orders set status = 'PICKED_UP' where id = ?")
        .param(collected)
        .update();
    cancel(staff, collected, 1)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("ORDER_STATUS_NOT_ALLOWED");

    cancel(worker(tenant, location, Role.MANAGER), paid, 1).expectStatus().isOk();
    await()
        .atMost(WAIT)
        .untilAsserted(() -> assertThat(orderPaymentStatus(paid)).isEqualTo("REFUNDED"));
    assertThat(refunds(paid)).isOne();
  }

  /**
   * With a manager's approval from the till (KAN-363), which works once and for that order only.
   */
  @Test
  void cancellingPaidOrder_byStaffWithApproval_refundsIt() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID paid = order(tenant, location, customer);
    stripeOrders.paid(tenant, paid, intentId());
    UUID another =
        stripeOrders.save(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-2"));
    stripeOrders.paid(tenant, another, intentId());
    stubRefund();
    String email = newEmail();
    UUID staffId = saveUser(tenant, email, Role.STAFF).getId();
    TestStaff.assign(JdbcClient.create(dataSource), tenant.getId(), staffId, location);
    ApiSession staff = browser(tenant);
    staff.signIn(email, PASSWORD);
    UUID approval = approve(tenant, location, staffId, paid);

    cancelApproved(staff, another, approval)
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("APPROVAL_NOT_VALID");
    assertThat(refunds(another)).isZero();
    // A manager of another location gave this one, on that location's till.
    UUID elsewhere = stripeAccounts.saveLocation(tenant);
    cancelApproved(staff, paid, approve(tenant, elsewhere, staffId, paid))
        .expectStatus()
        .isEqualTo(422);
    assertThat(refunds(paid)).isZero();
    cancelApproved(staff, paid, approval).expectStatus().isOk();

    await()
        .atMost(WAIT)
        .untilAsserted(() -> assertThat(orderPaymentStatus(paid)).isEqualTo("REFUNDED"));
    assertThat(refunds(paid)).isOne();
    // The refund is the manager's decision, so it counts for their limit.
    assertThat(
            JdbcClient.create(dataSource)
                .sql(
                    """
                    select r.requested_by = a.approved_by from refunds r
                      join staff_approvals a on a.order_id = r.order_id
                     where a.id = ?
                    """)
                .param(approval)
                .query(Boolean.class)
                .single())
        .isTrue();
  }

  /** Stands for the manager entering their PIN on a till, which StaffPinE2eIT covers. */
  private UUID approve(Tenant tenant, UUID location, UUID staff, UUID order) {
    UUID manager = saveUser(tenant, newEmail(), Role.MANAGER).getId();
    JdbcClient jdbc = JdbcClient.create(dataSource);
    UUID device =
        jdbc.sql(
                """
                insert into devices (id, tenant_id, location_id, name, kind, credential_hash, paired_by)
                values (gen_random_uuid(), ?, ?, 'Front counter', 'TILL', ?, ?) returning id
                """)
            .params(tenant.getId(), location, TestData.hex(64), manager)
            .query(UUID.class)
            .single();
    return jdbc.sql(
            """
            insert into staff_approvals (id, tenant_id, device_id, action, order_id, requested_by,
             approved_by, expires_at)
            values (gen_random_uuid(), ?, ?, 'CANCEL_ORDER', ?, ?, ?, now() + interval '5 minutes') returning id
            """)
        .params(tenant.getId(), device, order, staff, manager)
        .query(UUID.class)
        .single();
  }

  private static ResponseSpec cancelApproved(ApiSession session, UUID order, UUID approval) {
    return session.send(
        HttpMethod.PATCH,
        "/api/v1/orders/%s/status".formatted(order),
        Map.of("status", "CANCELLED", "approvalId", approval),
        headers -> headers.set(HttpHeaders.IF_MATCH, "\"1\""));
  }

  @Test
  void paymentConfirmedWhileTheOrderIsCancelled_isGivenBackOnce() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID order = order(tenant, location, customer);
    String intent = intentId();
    stripeOrders.started(tenant, order, intent, PaymentStatus.REQUIRES_PAYMENT_METHOD);
    // The customer confirmed just before the cancel reached Stripe.
    stubIntent(tenant, location, order, intent, "succeeded");
    stubRefund();
    String success = succeeded(tenant, location, order, intent);

    // The cancellation commits, and its follow-up runs while the payment's webhook arrives.
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(
                status -> statuses.cancelByCustomer(order, customer, version(0), "")));
    StripeStub.deliverFrom(browser(tenant), location, success).expectStatus().isOk();

    await()
        .atMost(WAIT)
        .untilAsserted(() -> assertThat(orderPaymentStatus(order)).isEqualTo("REFUNDED"));
    assertThat(TwoTenants.as(tenant, () -> cancelledOrders.settle(order))).isEmpty();
    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/refunds"))
            .withRequestBody(containing("payment_intent=" + intent)));
    stripeApi.verify(0, postRequestedFor(urlPathEqualTo(cancelPath(intent))));
    assertThat(refunds(order)).isOne();
    assertThat(flag(intent)).isEmpty();
  }

  private ApiSession worker(Tenant tenant, UUID location, Role role) {
    String email = newEmail();
    UUID id = saveUser(tenant, email, role).getId();
    TestStaff.assign(JdbcClient.create(dataSource), tenant.getId(), id, location);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static ResponseSpec cancel(ApiSession session, UUID order, long version) {
    return session.send(
        HttpMethod.PATCH,
        "/api/v1/orders/%s/status".formatted(order),
        Map.of("status", "CANCELLED", "reason", "Kitchen update"),
        headers -> headers.set(HttpHeaders.IF_MATCH, "\"%d\"".formatted(version)));
  }

  private UUID order(Tenant tenant, UUID location, UUID customer) {
    return stripeOrders.save(
        tenant, cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"));
  }

  /** Stripe reads the intent in this status, and cancels it when asked. */
  private void stubIntent(Tenant tenant, UUID location, UUID order, String intent, String status) {
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/payment_intents/%s".formatted(intent)))
            .willReturn(json(intentBody(tenant, location, order, intent, status))));
    stripeApi.stubFor(
        post(urlPathEqualTo(cancelPath(intent)))
            .willReturn(json(intentBody(tenant, location, order, intent, "canceled"))));
  }

  /** Stripe answers a refund request with a refund that succeeded. */
  private void stubRefund() {
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/refunds"))
            .willReturn(
                json(
                    """
                    {"id":"re_%s","object":"refund","amount":250,"status":"succeeded"}\
                    """
                        .formatted(TestData.hex(24)))));
  }

  private static String intentBody(
      Tenant tenant, UUID location, UUID order, String intent, String status) {
    String body =
        """
        {"id":"%s","object":"payment_intent","amount":250,"currency":"usd","status":"%s",\
        "metadata":{"tenantId":"%s","orderId":"%s","locationId":"%s"}}\
        """;
    return body.formatted(intent, status, tenant.getId(), order, location);
  }

  private static String succeeded(Tenant tenant, UUID location, UUID order, String intent) {
    String event =
        """
        {"id":"evt_%s","object":"event","type":"payment_intent.succeeded","data":{"object":%s}}\
        """;
    return event.formatted(
        TestData.hex(24), intentBody(tenant, location, order, intent, "succeeded"));
  }

  private String paymentStatus(String intent) {
    return JdbcClient.create(dataSource)
        .sql("select status from payments where external_id = ?")
        .param(intent)
        .query(String.class)
        .single();
  }

  private String orderPaymentStatus(UUID order) {
    return JdbcClient.create(dataSource)
        .sql("select payment_status from orders where id = ?")
        .param(order)
        .query(String.class)
        .single();
  }

  private String flag(String intent) {
    return JdbcClient.create(dataSource)
        .sql("select coalesce(flag_reason, '') from payments where external_id = ?")
        .param(intent)
        .query(String.class)
        .single();
  }

  private long refunds(UUID order) {
    return JdbcClient.create(dataSource)
        .sql("select count(*) from refunds where order_id = ?")
        .param(order)
        .query(Long.class)
        .single();
  }

  private static ResponseDefinitionBuilder json(String body) {
    return aResponse().withHeader("Content-Type", "application/json").withBody(body);
  }

  private static String cancelPath(String intent) {
    return "/v1/payment_intents/%s/cancel".formatted(intent);
  }

  private static String intentId() {
    return "pi_%s".formatted(TestData.hex(24));
  }

  private static IfMatch version(long version) {
    return IfMatch.require("\"%d\"".formatted(version));
  }
}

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
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Refunds made in a restaurant's own Stripe Dashboard over real HTTP (KAN-224), with Stripe's API
 * stubbed: Stripe's refund events record the refund once, matched by Stripe's refund id, with the
 * same effects on the order as a Dishpatch refund, and Dishpatch returns its fee's share on the
 * platform account, since Stripe does not.
 */
class DashboardRefundE2eIT extends ApiE2eTest {

  private static final String FEE_REFUNDS = "/v1/application_fees/fee_1/refunds";

  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private DataSource dataSource;

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void dashboardRefund_isRecordedOnTheOrder_andReturnsTheFeeShare() {
    Paid paid = paidOrder(newTenant());
    stubFee(0);
    stubFeeReturn(100);
    ApiSession owner = signedIn(paid.tenant(), Role.OWNER);

    deliver(paid, refundEvent(paid, "refund.created", "re_" + TestData.hex(24), 250));

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(paymentStatus(paid)).isEqualTo("REFUNDED"));
    owner
        .get(path(paid.order()))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.refunded")
        .isEqualTo("2.50")
        .jsonPath("$.refunds[0].source")
        .isEqualTo("STRIPE_DASHBOARD")
        .jsonPath("$.refunds[0].status")
        .isEqualTo("SUCCEEDED")
        .jsonPath("$.refunds[0].requestedBy")
        .doesNotExist();
    stripeApi.verify(
        1, postRequestedFor(urlPathEqualTo(FEE_REFUNDS)).withRequestBody(containing("amount=100")));
    assertThat(feeReturned(paid)).containsExactly(new BigDecimal("1.00"));
  }

  @Test
  void theSameRefundDeliveredAgain_isRecordedOnce() {
    Paid paid = paidOrder(newTenant());
    stubFee(0);
    stubFeeReturn(40);
    String refundId = "re_" + TestData.hex(24);

    String created = refundEvent(paid, "refund.created", refundId, 100);
    deliver(paid, created);
    deliver(paid, created);
    deliver(paid, refundEvent(paid, "refund.updated", refundId, 100));

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(processed(paid)).isEqualTo(2));
    assertThat(refundCount(paid)).isEqualTo(1);
    assertThat(paymentStatus(paid)).isEqualTo("PARTIALLY_REFUNDED");
    // The created and updated events can be processed at the same time, and both may ask Stripe
    // before one of them saves the refund; the shared idempotency key makes Stripe return the fee
    // once, and the refund's unique Stripe id keeps one row.
    List<LoggedRequest> feeReturns =
        stripeApi.findAll(postRequestedFor(urlPathEqualTo(FEE_REFUNDS)));
    assertThat(feeReturns).isNotEmpty();
    assertThat(feeReturns)
        .allSatisfy(request -> {
          assertThat(request.getHeader("Idempotency-Key")).isEqualTo("refund-fee-" + refundId);
          assertThat(request.getBodyAsString()).contains("amount=40");
        });
    assertThat(feeReturned(paid)).containsExactly(new BigDecimal("0.40"));
  }

  @Test
  void dashboardRefundAfterDishpatchPartialRefund_areEachRecordedOnce() {
    Paid paid = paidOrder(newTenant());
    String dishpatchRefund = "re_" + TestData.hex(24);
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/refunds"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"id":"%s","object":"refund","amount":100,"status":"succeeded"}\
                        """
                            .formatted(dishpatchRefund))));
    ApiSession owner = signedIn(paid.tenant(), Role.OWNER);
    owner
        .send(
            HttpMethod.POST,
            path(paid.order()),
            Map.of("kind", "AMOUNT", "amount", "1.00", "reason", "Missing drink"),
            headers -> headers.set("Idempotency-Key", "key-1"))
        .expectStatus()
        .isAccepted();
    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(paymentStatus(paid)).isEqualTo("PARTIALLY_REFUNDED"));
    stubFee(40);
    stubFeeReturn(60);

    deliver(paid, refundEvent(paid, "refund.created", "re_" + TestData.hex(24), 150));

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(paymentStatus(paid)).isEqualTo("REFUNDED"));
    assertThat(refundCount(paid)).isEqualTo(2);
    stripeApi.verify(
        1, postRequestedFor(urlPathEqualTo(FEE_REFUNDS)).withRequestBody(containing("amount=60")));
    assertThat(feeReturned(paid)).contains(new BigDecimal("0.60"));
  }

  @Test
  void dashboardRefundOfMoreThanTheOrderHasLeft_isRecorded_andStaffAreTold() {
    Paid paid = paidOrder(newTenant());
    stubFee(0);
    stubFeeReturn(100);
    JdbcClient jdbc = JdbcClient.create(dataSource);
    // The order came to less after it was paid.
    jdbc.sql("update orders set total = 2.00, subtotal = 2.00 where id = ?")
        .param(paid.order())
        .update();

    deliver(paid, refundEvent(paid, "refund.created", "re_" + TestData.hex(24), 250));

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(paymentStatus(paid)).isEqualTo("REFUNDED"));
    assertThat(processed(paid)).isEqualTo(1);
    assertThat(
            jdbc.sql("select flag_reason from payments where external_id = ?")
                .param(paid.intentId())
                .query(String.class)
                .single())
        .contains("2.50 USD went back in the Stripe Dashboard, but the order had only 2.00 left");
  }

  @Test
  void refundsOfPaymentsMadeElsewhere_changeNothing() {
    Paid paid = paidOrder(newTenant());
    Paid unknown = new Paid(paid.tenant(), paid.location(), paid.order(), "pi_" + TestData.hex(24));

    deliver(paid, refundEvent(unknown, "refund.created", "re_" + TestData.hex(24), 250));

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() ->
            assertThat(
                    JdbcClient.create(dataSource)
                        .sql("select status from integration_events where tenant_id = ?")
                        .param(paid.tenant().getId())
                        .query(String.class)
                        .single())
                .isEqualTo("IGNORED"));
    assertThat(refundCount(paid)).isZero();
    assertThat(paymentStatus(paid)).isEqualTo("PAID");
  }

  private void deliver(Paid paid, String event) {
    StripeStub.deliverFrom(browser(paid.tenant()), paid.location(), event).expectStatus().isOk();
  }

  private static String refundEvent(Paid paid, String type, String refundId, long amount) {
    String event =
        """
        {"id":"evt_%s","object":"event","type":"%s","data":{"object":\
        {"id":"%s","object":"refund","payment_intent":"%s","charge":"ch_1","amount":%d,\
        "currency":"usd","status":"succeeded","metadata":{}}}}\
        """;
    return event.formatted(TestData.hex(24), type, refundId, paid.intentId(), amount);
  }

  private void stubFee(long alreadyReturned) {
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/application_fees"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"object":"list","has_more":false,"data":[{"id":"fee_1",\
                        "object":"application_fee","amount":100,"amount_refunded":%d,\
                        "currency":"usd"}]}\
                        """
                            .formatted(alreadyReturned))));
    stripeApi.stubFor(
        get(urlPathEqualTo(FEE_REFUNDS))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"object\":\"list\",\"has_more\":false,\"data\":[]}")));
  }

  private void stubFeeReturn(long amount) {
    stripeApi.stubFor(
        post(urlPathEqualTo(FEE_REFUNDS))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"id":"fr_%s","object":"fee_refund","amount":%d,"currency":"usd"}\
                        """
                            .formatted(TestData.hex(12), amount))));
  }

  /** What each of the order's refunds returned of the Dishpatch fee, as stored. */
  private List<BigDecimal> feeReturned(Paid paid) {
    return JdbcClient.create(dataSource)
        .sql("select fee_returned from refunds where order_id = ? order by created_at")
        .param(paid.order())
        .query(BigDecimal.class)
        .list();
  }

  private String paymentStatus(Paid paid) {
    return JdbcClient.create(dataSource)
        .sql("select payment_status from orders where id = ?")
        .param(paid.order())
        .query(String.class)
        .single();
  }

  private long refundCount(Paid paid) {
    return JdbcClient.create(dataSource)
        .sql("select count(*) from refunds where order_id = ?")
        .param(paid.order())
        .query(Long.class)
        .single();
  }

  private long processed(Paid paid) {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select count(*) from integration_events
            where tenant_id = ? and status = 'PROCESSED'
            """)
        .param(paid.tenant().getId())
        .query(Long.class)
        .single();
  }

  private Paid paidOrder(Tenant tenant) {
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID order =
        stripeOrders.save(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"));
    String intent = "pi_%s".formatted(TestData.hex(24));
    stripeOrders.paid(tenant, order, intent);
    return new Paid(tenant, location, order, intent);
  }

  private ApiSession signedIn(Tenant tenant, Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static String path(UUID order) {
    return "/api/v1/orders/%s/refunds".formatted(order);
  }

  private record Paid(Tenant tenant, UUID location, UUID order, String intentId) {}
}

package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Disputes over real HTTP (KAN-223), with Stripe's API stubbed: dispute events record the dispute
 * on its order, and a lost dispute returns what is left of the Dishpatch fee to the restaurant on
 * the platform account, once, whatever refunds already returned. A won dispute keeps the fee.
 */
class DisputeE2eIT extends ApiE2eTest {

  private static final String FEES = "/v1/application_fees";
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
  void aLostDisputeWithNoRefund_returnsTheWholeFee_andTheOrderShowsIt() {
    Paid paid = paidOrder(newTenant());
    stubFee(100, 0);
    stubFeeReturn(100);
    ApiSession owner = signedIn(paid.tenant(), Role.OWNER);

    deliver(paid, "charge.dispute.created", "needs_response");
    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(dispute(paid, "status")).isEqualTo("NEEDS_RESPONSE"));
    owner
        .get(path(paid.order()))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].providerId")
        .isEqualTo(paid.disputeId())
        .jsonPath("$[0].amount")
        .isEqualTo("2.50")
        .jsonPath("$[0].status")
        .isEqualTo("NEEDS_RESPONSE")
        .jsonPath("$[0].outcome")
        .doesNotExist();

    deliver(paid, "charge.dispute.closed", "lost");

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(dispute(paid, "fee_returned")).isEqualTo("1.00"));
    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo(FEE_REFUNDS))
            .withHeader("Idempotency-Key", equalTo("dispute-fee-" + paid.disputeId()))
            .withRequestBody(containing("amount=100")));
    owner
        .get(path(paid.order()))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].outcome")
        .isEqualTo("LOST")
        .jsonPath("$[0].feeReturned")
        .isEqualTo("1.00");
  }

  @Test
  void lostDisputeAfterPartialRefund_returnsOnlyWhatIsLeft() {
    Paid paid = paidOrder(newTenant());
    stubFee(100, 37);
    stubFeeReturn(63);

    deliver(paid, "charge.dispute.closed", "lost");

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(dispute(paid, "fee_returned")).isEqualTo("0.63"));
    stripeApi.verify(
        1, postRequestedFor(urlPathEqualTo(FEE_REFUNDS)).withRequestBody(containing("amount=63")));
  }

  @Test
  void lostDisputeAfterFullRefund_returnsNothing() {
    Paid paid = paidOrder(newTenant());
    stubFee(100, 100);

    deliver(paid, "charge.dispute.closed", "lost");

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(dispute(paid, "outcome")).isEqualTo("LOST"));
    assertThat(dispute(paid, "fee_returned")).isEqualTo("0.00");
    assertThat(dispute(paid, "fee_refund_id")).isNull();
    stripeApi.verify(0, postRequestedFor(urlPathEqualTo(FEE_REFUNDS)));
  }

  @Test
  void aWonDispute_keepsTheFee() {
    Paid paid = paidOrder(newTenant());

    deliver(paid, "charge.dispute.closed", "won");

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(dispute(paid, "outcome")).isEqualTo("WON"));
    stripeApi.verify(0, getRequestedFor(urlPathEqualTo(FEES)));
    stripeApi.verify(0, postRequestedFor(urlPathEqualTo(FEE_REFUNDS)));
  }

  @Test
  void aRedeliveredCloseEvent_returnsTheFeeOnce() {
    Paid paid = paidOrder(newTenant());
    stubFee(100, 0);
    stubFeeReturn(100);
    String closed = event(paid, "charge.dispute.closed", "lost");
    ApiSession stripe = browser(paid.tenant());

    StripeStub.deliverFrom(stripe, paid.location(), closed).expectStatus().isOk();
    StripeStub.deliverFrom(stripe, paid.location(), closed).expectStatus().isOk();
    StripeStub.deliverFrom(stripe, paid.location(), event(paid, "charge.dispute.updated", "lost"))
        .expectStatus()
        .isOk();

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() ->
            assertThat(
                    JdbcClient.create(dataSource)
                        .sql(
                            """
                            select count(*) from integration_events
                            where tenant_id = ? and status = 'PROCESSED'
                            """)
                        .param(paid.tenant().getId())
                        .query(Long.class)
                        .single())
                .isEqualTo(2));
    assertThat(dispute(paid, "fee_returned")).isEqualTo("1.00");
    stripeApi.verify(1, postRequestedFor(urlPathEqualTo(FEE_REFUNDS)));
  }

  @Test
  void otherRestaurantsAndStaff_cannotSeeTheDisputes() {
    Paid paid = paidOrder(newTenant());

    signedIn(newTenant(), Role.OWNER).get(path(paid.order())).expectStatus().isNotFound();
    signedIn(paid.tenant(), Role.STAFF).get(path(paid.order())).expectStatus().isForbidden();
    browser(paid.tenant()).get(path(paid.order())).expectStatus().isUnauthorized();
  }

  private void deliver(Paid paid, String type, String status) {
    StripeStub.deliverFrom(browser(paid.tenant()), paid.location(), event(paid, type, status))
        .expectStatus()
        .isOk();
  }

  private static String event(Paid paid, String type, String status) {
    String event =
        """
        {"id":"evt_%s","object":"event","type":"%s","data":{"object":\
        {"id":"%s","object":"dispute","payment_intent":"%s","charge":"%s","amount":250,\
        "currency":"usd","reason":"fraudulent","status":"%s",\
        "evidence_details":{"due_by":1805212800}}}}\
        """;
    return event.formatted(
        TestData.hex(24), type, paid.disputeId(), paid.intentId(), paid.chargeId(), status);
  }

  private void stubFee(long amount, long refunded) {
    stripeApi.stubFor(
        get(urlPathEqualTo(FEES))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"object":"list","has_more":false,"data":[{"id":"fee_1",\
                        "object":"application_fee","amount":%d,"amount_refunded":%d,\
                        "currency":"usd"}]}\
                        """
                            .formatted(amount, refunded))));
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
                        {"id":"fr_1","object":"fee_refund","amount":%d,"currency":"usd",\
                        "fee":"fee_1"}\
                        """
                            .formatted(amount))));
  }

  private String dispute(Paid paid, String column) {
    return JdbcClient.create(dataSource)
        .sql(
            "select cast(%s as varchar(255)) from disputes where external_id = ?".formatted(column))
        .param(paid.disputeId())
        .query(String.class)
        .optional()
        .orElse(null);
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
    return new Paid(
        tenant,
        location,
        order,
        intent,
        "ch_%s".formatted(TestData.hex(24)),
        "dp_%s".formatted(TestData.hex(24)));
  }

  private ApiSession signedIn(Tenant tenant, Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static String path(UUID order) {
    return "/api/v1/orders/%s/disputes".formatted(order);
  }

  private record Paid(
      Tenant tenant,
      UUID location,
      UUID order,
      String intentId,
      String chargeId,
      String disputeId) {}
}

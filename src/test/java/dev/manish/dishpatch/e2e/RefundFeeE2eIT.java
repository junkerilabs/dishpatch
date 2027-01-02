package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.pricing.DishpatchFee;
import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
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
 * Refunds of an order with an online ordering fee, over real HTTP (KAN-226), on the $40.00 example:
 * four $10.00 items where the customer paid the $1.00 service fee. An item refund gives back the
 * items' share of the fee, a full refund gives back everything, Stripe is asked to return the
 * Dishpatch fee in proportion, and the order's snapshot decides, whatever the location's setting is
 * now.
 */
class RefundFeeE2eIT extends ApiE2eTest {

  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private DataSource dataSource;

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void aTenDollarItem_givesBackItsShareOfTheFee_andStripeReturnsTheApplicationFee() {
    Paid paid = paidOrder(newTenant());
    stubRefund("pending");
    ApiSession owner = signedIn(paid.tenant(), Role.OWNER);

    owner
        .post(quotePath(paid.order()), itemBody(owner, paid.order(), 1))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.amount")
        .isEqualTo("10.25")
        .jsonPath("$.feeShare")
        .isEqualTo("0.25");
    refund(owner, paid.order(), itemBody(owner, paid.order(), 1)).expectStatus().isAccepted();

    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() ->
            stripeApi.verify(
                1,
                postRequestedFor(urlPathEqualTo("/v1/refunds"))
                    .withRequestBody(containing("amount=1025"))
                    .withRequestBody(containing("refund_application_fee=true"))));
  }

  @Test
  void oneOfTwoUnitsRefunded_showsOnTheOrdersLine() {
    Paid paid = paidOrder(newTenant(), 2);
    stubRefund("succeeded");
    ApiSession owner = signedIn(paid.tenant(), Role.OWNER);
    assertThat(line(owner, paid.order()).get("refundedQuantity").asInt()).isZero();

    refund(owner, paid.order(), itemBody(owner, paid.order(), 1)).expectStatus().isAccepted();

    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() ->
            assertThat(line(owner, paid.order()).get("refundedQuantity").asInt()).isEqualTo(1));
    assertThat(line(owner, paid.order()).get("quantity").asInt()).isEqualTo(2);
    owner
        .post(quotePath(paid.order()), itemBody(owner, paid.order(), 2))
        .expectStatus()
        .is4xxClientError()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("REFUND_MORE_THAN_LEFT");
  }

  @Test
  void aFullRefund_givesBackEverything_feeIncluded() {
    Paid paid = paidOrder(newTenant());
    stubRefund("pending");
    ApiSession owner = signedIn(paid.tenant(), Role.OWNER);

    owner
        .post(quotePath(paid.order()), Map.of("kind", "FULL"))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.amount")
        .isEqualTo("41.00")
        .jsonPath("$.paidBackInFull")
        .isEqualTo(true);
    refund(owner, paid.order(), Map.of("kind", "FULL", "reason", "Cold food"))
        .expectStatus()
        .isAccepted();

    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() ->
            stripeApi.verify(
                1,
                postRequestedFor(urlPathEqualTo("/v1/refunds"))
                    .withRequestBody(containing("amount=4100"))
                    .withRequestBody(containing("refund_application_fee=true"))));
  }

  @Test
  void theOrdersSnapshotDecides_afterTheFeeSettingChanged_andMoreThanIsLeftIsRefused() {
    Paid paid = paidOrder(newTenant());
    JdbcClient.create(dataSource)
        .sql("update locations set fee_payer = 'RESTAURANT' where id = ?")
        .param(paid.location())
        .update();
    ApiSession owner = signedIn(paid.tenant(), Role.OWNER);

    owner
        .post(quotePath(paid.order()), itemBody(owner, paid.order(), 1))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.feeShare")
        .isEqualTo("0.25");
    owner
        .post(quotePath(paid.order()), Map.of("kind", "AMOUNT", "amount", "41.01"))
        .expectStatus()
        .is4xxClientError()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("REFUND_EXCEEDS_REMAINING");
    stripeApi.verify(
        0,
        postRequestedFor(urlPathEqualTo("/v1/refunds"))
            .withRequestBody(containing("payment_intent=" + paid.intent())));
  }

  private static Map<String, Object> itemBody(ApiSession owner, UUID order, int units) {
    return Map.of(
        "kind",
        "ITEMS",
        "reason",
        "Missing items",
        "items",
        List.of(Map.of("lineId", line(owner, order).get("lineId").asString(), "units", units)));
  }

  /** The order's one line, as the order itself shows it (what a refund screen has). */
  private static JsonNode line(ApiSession owner, UUID order) {
    return JsonMapper.shared()
        .readTree(
            owner
                .get("/api/v1/orders/%s".formatted(order))
                .expectStatus()
                .isOk()
                .expectBody()
                .returnResult()
                .getResponseBody())
        .get("lines")
        .get(0);
  }

  private void stubRefund(String status) {
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/refunds"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"id":"re_%s","object":"refund","status":"%s"}\
                        """
                            .formatted(TestData.hex(24), status))));
  }

  private Paid paidOrder(Tenant tenant) {
    return paidOrder(tenant, 4);
  }

  private Paid paidOrder(Tenant tenant, int units) {
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID order =
        stripeOrders.save(
            tenant,
            cola ->
                OrderFixtures.withFees(
                    OrderFixtures.customerPickupPaidOnline(
                        location, customer, cola, "MS-1", Money.of("10.00", "USD"), units),
                    FeePayer.CUSTOMER_PLATFORM_FEE,
                    DishpatchFee.of(Money.of("1.00", "USD")),
                    Optional.empty()));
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

  private static ResponseSpec refund(ApiSession session, UUID order, Map<String, ?> body) {
    return session.send(
        HttpMethod.POST,
        "/api/v1/orders/%s/refunds".formatted(order),
        body,
        headers -> headers.set("Idempotency-Key", "key-%s".formatted(TestData.hex(8))));
  }

  private static String quotePath(UUID order) {
    return "/api/v1/orders/%s/refunds/quote".formatted(order);
  }

  private record Paid(Tenant tenant, UUID location, UUID order, String intent) {}
}

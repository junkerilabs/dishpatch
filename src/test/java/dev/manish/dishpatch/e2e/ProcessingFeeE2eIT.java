package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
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
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * What Stripe really charged for a payment, over real HTTP (KAN-225), with Stripe's API stubbed: a
 * late {@code charge.updated} names the charge's balance transaction, whose {@code stripe_fee}
 * parts are stored with their difference from the order's estimate, and {@code
 * application_fee.created} on the platform endpoint records the application fee.
 */
class ProcessingFeeE2eIT extends ApiE2eTest {

  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private DataSource dataSource;

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void lateChargeUpdate_storesStripesActualFee_andAnInternationalCardsDifference() {
    Started started = startedPayment(newTenant());
    String charge = "ch_%s".formatted(TestData.hex(24));
    String transaction = "txn_%s".formatted(TestData.hex(24));
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/balance_transactions/%s".formatted(transaction)))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"id":"%s","object":"balance_transaction","fee":190,\
                        "fee_details":[{"type":"stripe_fee","amount":90,"currency":"usd"},\
                        {"type":"application_fee","amount":100,"currency":"usd"}]}\
                        """
                            .formatted(transaction))));

    deliver(started, chargeEvent("charge.succeeded", started.intentId(), charge, null));
    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(column(started, "charge_id")).isEqualTo(charge));
    assertThat(column(started, "actual_processing_fee")).isEmpty();

    deliver(started, chargeEvent("charge.updated", started.intentId(), charge, transaction));

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () -> assertThat(column(started, "balance_transaction_id")).isEqualTo(transaction));
    BigDecimal estimated = new BigDecimal(column(started, "estimated_processing_fee"));
    assertThat(estimated).isPositive();
    assertThat(new BigDecimal(column(started, "actual_processing_fee")))
        .isEqualByComparingTo("0.90");
    assertThat(new BigDecimal(column(started, "processing_fee_difference")))
        .isEqualByComparingTo(new BigDecimal("0.90").subtract(estimated))
        .isPositive();
    stripeApi.verify(
        1,
        getRequestedFor(urlPathEqualTo("/v1/balance_transactions/%s".formatted(transaction)))
            .withHeader("Stripe-Account", equalTo(StripeStub.accountId(started.location()))));
  }

  @Test
  void applicationFeeCreated_onThePlatformEndpoint_recordsTheFee() {
    Started started = startedPayment(newTenant());
    String charge = "ch_%s".formatted(TestData.hex(24));
    deliver(started, chargeEvent("charge.succeeded", started.intentId(), charge, null));
    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(column(started, "charge_id")).isEqualTo(charge));
    String fee = "fee_%s".formatted(TestData.hex(16));
    String event =
        """
        {"id":"evt_%s","object":"event","type":"application_fee.created","data":{"object":\
        {"id":"%s","object":"application_fee","account":"%s","charge":"%s","amount":100}}}\
        """
            .formatted(TestData.hex(24), fee, StripeStub.accountId(started.location()), charge);

    StripeStub.deliverToPlatform(
            browser(started.tenant()),
            event,
            StripeStub.signed(event, StripeStub.PLATFORM_WEBHOOK_SECRET))
        .expectStatus()
        .isOk();

    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> assertThat(column(started, "application_fee_id")).isEqualTo(fee));
  }

  private void deliver(Started started, String event) {
    StripeStub.deliverFrom(browser(started.tenant()), started.location(), event)
        .expectStatus()
        .isOk();
  }

  private static String chargeEvent(
      String type, String intentId, String chargeId, String transaction) {
    String balance =
        transaction == null ? "" : ",\"balance_transaction\":\"%s\"".formatted(transaction);
    String event =
        """
        {"id":"evt_%s","object":"event","type":"%s","data":{"object":\
        {"id":"%s","object":"charge","payment_intent":"%s","amount":350,"currency":"usd",\
        "status":"succeeded"%s}}}\
        """;
    return event.formatted(TestData.hex(24), type, chargeId, intentId, balance);
  }

  private String column(Started started, String name) {
    return JdbcClient.create(dataSource)
        .sql(
            "select coalesce(cast(%s as varchar(255)), '') from payments where external_id = ?"
                .formatted(name))
        .param(started.intentId())
        .query(String.class)
        .single();
  }

  private Started startedPayment(Tenant tenant) {
    UUID location = stripeAccounts.saveLocation(tenant);
    String email = newEmail();
    UUID customer = saveUser(tenant, email, Role.CUSTOMER).getId();
    UUID order =
        stripeOrders.save(
            tenant,
            cola ->
                OrderFixtures.withFees(
                    OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"),
                    FeePayer.CUSTOMER_PLATFORM_FEE,
                    DishpatchFee.of(Money.of("1.00", "USD")),
                    Optional.empty()));
    String intentId = "pi_%s".formatted(TestData.hex(24));
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/payment_intents"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"id":"%1$s","object":"payment_intent","amount":350,"currency":"usd",\
                        "status":"requires_payment_method","client_secret":"%1$s_secret_e2e"}\
                        """
                            .formatted(intentId))));
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    session.post("/api/v1/orders/%s/payment".formatted(order), Map.of()).expectStatus().isOk();
    return new Started(tenant, location, intentId);
  }

  private record Started(Tenant tenant, UUID location, String intentId) {}
}

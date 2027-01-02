package dev.manish.dishpatch.payment.infrastructure;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundKind;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

/** Refunds as they go to Stripe over HTTP, against an in-process stub of Stripe's API. */
class StripeRefundsTest {

  private static final WireMockServer STRIPE =
      new WireMockServer(WireMockConfiguration.options().dynamicPort());

  private static final Instant NOW = Instant.parse("2027-03-15T16:00:00Z");

  private final UUID tenantId = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private StripeRefunds refunds;
  private Refund refund;
  private TenantContext.Scope tenant;

  @BeforeAll
  static void startStripe() {
    STRIPE.start();
  }

  @AfterAll
  static void stopStripe() {
    STRIPE.stop();
  }

  @BeforeEach
  void configure() {
    STRIPE.resetAll();
    tenant = TenantContext.open(tenantId);
    refunds =
        new StripeRefunds(
            new StripeClients(
                ConnectedAccounts.platform(STRIPE.baseUrl()),
                ConnectedAccounts.holding(
                    ConnectedAccounts.charging(location, ConnectedAccounts.ACCOUNT_ID)),
                mock(PaymentRepository.class)),
            Clock.fixed(NOW, ZoneOffset.UTC));
    Payment payment =
        Payment.stripe(
            UUID.randomUUID(), location, 1, "pi_1", PaymentStatus.SUCCEEDED, Money.of("10", "USD"));
    ReflectionTestUtils.setField(payment, "id", UUID.randomUUID());
    refund =
        Refund.request(
            payment,
            RefundKind.AMOUNT,
            new Refund.Request(
                Money.of("3.25", "USD"), Map.of(), false, "Cold", UUID.randomUUID()));
    ReflectionTestUtils.setField(refund, "id", UUID.randomUUID());
    ReflectionTestUtils.setField(refund, "createdAt", NOW);
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void create_sendsTheAmountInCentsToTheConnectedAccount_withTheRefundsOwnKey() {
    stubCreated();

    StripeRefunds.ProviderRefund sent = refunds.create(tenantId, refund, "pi_1", true);

    assertThat(sent).isEqualTo(new StripeRefunds.ProviderRefund("re_1", "pending", null));
    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v1/refunds"))
            .withHeader("Idempotency-Key", equalTo("refund-%s".formatted(refund.getId())))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID))
            .withRequestBody(containing("payment_intent=pi_1"))
            .withRequestBody(containing("amount=325"))
            .withRequestBody(containing("refund_application_fee=true"))
            .withRequestBody(containing("metadata[refundId]=%s".formatted(refund.getId())))
            .withRequestBody(containing("metadata[tenantId]=%s".formatted(tenantId))));
    STRIPE.verify(0, getRequestedFor(urlPathEqualTo("/v1/refunds")));
  }

  @Test
  void stripeErrors_becomeProviderFailures() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/refunds"))
            .willReturn(
                aResponse()
                    .withStatus(500)
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"error\":{\"type\":\"api_error\",\"message\":\"down\"}}")));

    assertThatThrownBy(() -> refunds.create(tenantId, refund, "pi_1", false))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(PaymentErrorCode.PAYMENT_PROVIDER_FAILED));
  }

  @ParameterizedTest
  @ValueSource(strings = {"charge_disputed", "charge_already_refunded", "resource_missing"})
  void refundsStripeRefusesForGood_areRefused_notRetried(String code) {
    stubRefusal(code);

    assertThatThrownBy(() -> refunds.create(tenantId, refund, "pi_1", false))
        .isInstanceOfSatisfying(
            StripeRefunds.RefundRefusedException.class,
            refused -> assertThat(refused.reason()).isEqualTo(code));
  }

  @ParameterizedTest
  @ValueSource(strings = {"balance_insufficient", "anomalous_money_movement_request"})
  void refundsStripeMayTakeLater_areProviderFailures_soTheyAreSentAgain(String code) {
    stubRefusal(code);

    assertThatThrownBy(() -> refunds.create(tenantId, refund, "pi_1", false))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(PaymentErrorCode.PAYMENT_PROVIDER_FAILED));
  }

  private static void stubRefusal(String code) {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/refunds"))
            .willReturn(
                aResponse()
                    .withStatus(400)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"error":{"type":"invalid_request_error","code":"%s","message":"no"}}\
                        """
                            .formatted(code))));
  }

  @Test
  void create_afterStripeForgotTheKey_returnsTheRefundItAlreadyMade_andSendsNothing() {
    ReflectionTestUtils.setField(refund, "createdAt", NOW.minus(Duration.ofDays(2)));
    stubCreated();
    stubRefundsOfThePayment(
        """
        {"id":"re_other","object":"refund","status":"succeeded","metadata":{"refundId":"%s"}},
        {"id":"re_dashboard","object":"refund","status":"succeeded"},
        {"id":"re_1","object":"refund","status":"succeeded","metadata":{"refundId":"%s"}}
        """
            .formatted(UUID.randomUUID(), refund.getId()));

    StripeRefunds.ProviderRefund sent = refunds.create(tenantId, refund, "pi_1", true);

    assertThat(sent).isEqualTo(new StripeRefunds.ProviderRefund("re_1", "succeeded", null));
    STRIPE.verify(
        getRequestedFor(urlPathEqualTo("/v1/refunds"))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID))
            .withQueryParam("payment_intent", equalTo("pi_1")));
    STRIPE.verify(0, postRequestedFor(urlPathEqualTo("/v1/refunds")));
  }

  @Test
  void create_afterStripeForgotTheKey_sendsTheRefundThatNeverReachedIt() {
    ReflectionTestUtils.setField(refund, "createdAt", NOW.minus(Duration.ofDays(2)));
    stubCreated();
    stubRefundsOfThePayment("");

    StripeRefunds.ProviderRefund sent = refunds.create(tenantId, refund, "pi_1", true);

    assertThat(sent).isEqualTo(new StripeRefunds.ProviderRefund("re_1", "pending", null));
    STRIPE.verify(1, postRequestedFor(urlPathEqualTo("/v1/refunds")));
  }

  private static void stubCreated() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/refunds"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"id":"re_1","object":"refund","amount":325,"status":"pending"}\
                        """)));
  }

  private static void stubRefundsOfThePayment(String refunds) {
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/refunds"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"object":"list","url":"/v1/refunds","has_more":false,"data":[%s]}\
                        """
                            .formatted(refunds))));
  }
}

package dev.manish.dishpatch.payment.infrastructure;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundKind;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** Refunds as they go to Stripe over HTTP, against an in-process stub of Stripe's API. */
class StripeRefundsTest {

  private static final WireMockServer STRIPE =
      new WireMockServer(WireMockConfiguration.options().dynamicPort());

  private final UUID tenantId = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private final LocationIntegrations integrations = mock(LocationIntegrations.class);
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
    when(integrations.credentials(location, IntegrationProvider.STRIPE))
        .thenReturn(
            Optional.of(
                new IntegrationCredentials(
                    location,
                    IntegrationProvider.STRIPE,
                    Map.of(),
                    Map.of(StripeClients.SECRET_KEY_FIELD, TestData.secret("sk_test_", 24)))));
    refunds =
        new StripeRefunds(
            new StripeClients(
                integrations,
                new StripeProperties(
                    Duration.ofSeconds(5),
                    Duration.ofSeconds(5),
                    0,
                    Duration.ofMinutes(5),
                    STRIPE.baseUrl())));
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
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void create_sendsTheAmountInCentsWithTheRefundsOwnKey() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/refunds"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"id":"re_1","object":"refund","amount":325,"status":"pending"}\
                        """)));

    StripeRefunds.ProviderRefund sent = refunds.create(tenantId, refund, "pi_1");

    assertThat(sent).isEqualTo(new StripeRefunds.ProviderRefund("re_1", "pending", null));
    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v1/refunds"))
            .withHeader("Idempotency-Key", equalTo("refund-%s".formatted(refund.getId())))
            .withRequestBody(containing("payment_intent=pi_1"))
            .withRequestBody(containing("amount=325"))
            .withRequestBody(containing("metadata[refundId]=%s".formatted(refund.getId())))
            .withRequestBody(containing("metadata[tenantId]=%s".formatted(tenantId))));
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

    assertThatThrownBy(() -> refunds.create(tenantId, refund, "pi_1"))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(PaymentErrorCode.PAYMENT_PROVIDER_FAILED));
  }
}

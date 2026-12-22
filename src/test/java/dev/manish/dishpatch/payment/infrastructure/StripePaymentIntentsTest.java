package dev.manish.dishpatch.payment.infrastructure;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.Intent;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.NewIntent;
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

/** The Stripe calls as they go over HTTP, against an in-process stub of Stripe's API. */
class StripePaymentIntentsTest {

  private static final WireMockServer STRIPE =
      new WireMockServer(WireMockConfiguration.options().dynamicPort());
  private static final String PUBLISHABLE_KEY = TestData.secret("pk_test_", 24);
  private static final String SECRET_KEY = TestData.secret("sk_test_", 24);
  private static final String INTENT =
      """
      {"id":"pi_1","object":"payment_intent","amount":1250,"currency":"usd",\
      "status":"requires_payment_method","client_secret":"pi_1_secret_x"}\
      """;

  private final UUID tenantId = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private final UUID order = UUID.randomUUID();
  private final LocationIntegrations integrations = mock(LocationIntegrations.class);
  private StripePaymentIntents intents;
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
                    Map.of(StripeClients.PUBLISHABLE_KEY_FIELD, PUBLISHABLE_KEY),
                    Map.of(StripeClients.SECRET_KEY_FIELD, SECRET_KEY))));
    StripeProperties properties =
        new StripeProperties(
            Duration.ofSeconds(5),
            Duration.ofSeconds(5),
            0,
            Duration.ofMinutes(5),
            STRIPE.baseUrl());
    intents = new StripePaymentIntents(new StripeClients(integrations, properties));
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void create_sendsTheTotalInCentsWithTheKeyAndTheOrderInTheMetadata() {
    STRIPE.stubFor(post(urlPathEqualTo("/v1/payment_intents")).willReturn(json(INTENT)));

    Intent intent =
        intents.create(
            new NewIntent(tenantId, order, location, "MS-7", Money.of("12.50", "USD")), "key-1");

    assertThat(intent.id()).isEqualTo("pi_1");
    assertThat(intent.status()).isEqualTo(PaymentStatus.REQUIRES_PAYMENT_METHOD);
    assertThat(intent.clientSecret()).isEqualTo("pi_1_secret_x");
    assertThat(intent.payment().amountMinor()).isEqualTo(1250);
    assertThat(intent.payment().currency().getCurrencyCode()).isEqualTo("USD");
    assertThat(intent.payment().metadata()).isEmpty();
    assertThat(intent.toString()).doesNotContain("secret");
    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v1/payment_intents"))
            .withHeader("Idempotency-Key", equalTo("key-1"))
            .withHeader("Authorization", equalTo("Bearer %s".formatted(SECRET_KEY)))
            .withRequestBody(containing("amount=1250"))
            .withRequestBody(containing("currency=usd"))
            .withRequestBody(containing("automatic_payment_methods[enabled]=true"))
            .withRequestBody(containing("metadata[orderId]=%s".formatted(order)))
            .withRequestBody(containing("metadata[tenantId]=%s".formatted(tenantId)))
            .withRequestBody(containing("metadata[locationId]=%s".formatted(location))));
  }

  @Test
  void retrieve_readsTheLatestStatus() {
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/payment_intents/pi_1"))
            .willReturn(json(INTENT.replace("requires_payment_method", "succeeded"))));

    assertThat(intents.retrieve(location, "pi_1"))
        .hasValueSatisfying(
            intent -> assertThat(intent.status()).isEqualTo(PaymentStatus.SUCCEEDED));
  }

  @Test
  void retrieve_ofAnIntentTheAccountNoLongerHas_isEmpty() {
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/payment_intents/pi_gone"))
            .willReturn(
                aResponse()
                    .withStatus(404)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"error":{"type":"invalid_request_error","code":"resource_missing",\
                        "message":"No such payment_intent"}}
                        """)));

    assertThat(intents.retrieve(location, "pi_gone")).isEmpty();
  }

  @Test
  void cancel_returnsTheCancelledIntent() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/payment_intents/pi_1/cancel"))
            .willReturn(json(INTENT.replace("requires_payment_method", "canceled"))));

    assertThat(intents.cancel(location, "pi_1").status()).isEqualTo(PaymentStatus.CANCELED);
  }

  @Test
  void stripeErrors_becomeProviderFailures() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/payment_intents"))
            .willReturn(
                aResponse()
                    .withStatus(500)
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"error\":{\"type\":\"api_error\",\"message\":\"down\"}}")));
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/payment_intents/pi_1"))
            .willReturn(
                aResponse()
                    .withStatus(404)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        "{\"error\":{\"type\":\"invalid_request_error\",\"message\":\"gone\"}}")));

    assertProviderFailure(() ->
        intents.create(
            new NewIntent(tenantId, order, location, "MS-7", Money.of("1.00", "USD")), "k"));
    assertProviderFailure(() -> intents.retrieve(location, "pi_1"));
    assertProviderFailure(() -> intents.cancel(location, "pi_1"));
  }

  @Test
  void publishableKey_comesFromTheLocationSettings() {
    assertThat(intents.publishableKey(location)).isEqualTo(PUBLISHABLE_KEY);
  }

  private static ResponseDefinitionBuilder json(String body) {
    return aResponse().withHeader("Content-Type", "application/json").withBody(body);
  }

  private static void assertProviderFailure(Runnable call) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(PaymentErrorCode.PAYMENT_PROVIDER_FAILED));
  }
}

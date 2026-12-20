package dev.manish.dishpatch.payment.infrastructure;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.http.Fault;
import dev.manish.dishpatch.location.IntegrationConnectionTest.ConnectionResult;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The Stripe connection test reads the balance and turns each answer into words (KAN-145). */
class StripeConnectionTestTest {

  private static final String ERROR = "{\"error\":{\"type\":\"%s\",\"message\":\"Not real\"}}";

  private final WireMockServer stripeApi =
      new WireMockServer(WireMockConfiguration.options().dynamicPort());
  private StripeConnectionTest test;

  @BeforeEach
  void startStub() {
    stripeApi.start();
    StripeProperties properties =
        new StripeProperties(
            Duration.ofSeconds(2),
            Duration.ofSeconds(2),
            0,
            Duration.ofMinutes(5),
            stripeApi.baseUrl());
    test =
        new StripeConnectionTest(new StripeClients(mock(LocationIntegrations.class), properties));
  }

  @AfterEach
  void stopStub() {
    stripeApi.stop();
  }

  @Test
  void acceptedKey_isConnected_afterOneBalanceRead() {
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/balance"))
            .willReturn(okJson("{\"object\":\"balance\",\"available\":[],\"pending\":[]}")));

    ConnectionResult result = test.test(credentials());

    assertThat(result.connected()).isTrue();
    assertThat(test.provider()).isEqualTo(IntegrationProvider.STRIPE);
    stripeApi.verify(1, getRequestedFor(urlPathEqualTo("/v1/balance")));
  }

  @ParameterizedTest
  @CsvSource({
    "401, invalid_request_error, did not accept",
    "403, invalid_request_error, restricted",
    "500, api_error, could not check"
  })
  void refusals_sayWhatWentWrong(int status, String type, String words) {
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/balance"))
            .willReturn(
                aResponse()
                    .withStatus(status)
                    .withHeader("Content-Type", "application/json")
                    .withBody(ERROR.formatted(type))));

    ConnectionResult result = test.test(credentials());

    assertThat(result.connected()).isFalse();
    assertThat(result.detail()).contains(words);
  }

  @Test
  void unreachableStripe_saysToTryAgain() {
    stripeApi.stubFor(
        get(urlPathEqualTo("/v1/balance"))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

    ConnectionResult result = test.test(credentials());

    assertThat(result.connected()).isFalse();
    assertThat(result.detail()).contains("could not be reached");
  }

  private static IntegrationCredentials credentials() {
    return new IntegrationCredentials(
        UUID.randomUUID(),
        IntegrationProvider.STRIPE,
        Map.of(),
        Map.of("secretKey", "not_a_real_key", "webhookSecret", "whsec_not_real"));
  }
}

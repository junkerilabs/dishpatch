package dev.manish.dishpatch.payment.infrastructure;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.notContaining;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The wallets' switches as they go to an in-process stub of Stripe's API. */
class StripeWalletsTest {

  private static final String SETTINGS = "/v1/payment_method_configurations";

  private static final WireMockServer STRIPE =
      new WireMockServer(WireMockConfiguration.options().dynamicPort());

  private StripeWallets wallets;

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
    wallets = new StripeWallets(ConnectedAccounts.platform(STRIPE.baseUrl()));
  }

  @Test
  void turnOn_switchesOnOnlyTheWalletNobodyChose() {
    stripeHas(settings("pmc_1", "\"pmc_parent\"", "none", "on", "none", "off"));

    assertThat(wallets.turnOn("acct_1")).isTrue();

    STRIPE.verify(
        1,
        postRequestedFor(urlPathEqualTo(SETTINGS + "/pmc_1"))
            .withHeader("Stripe-Account", equalTo("acct_1"))
            .withRequestBody(containing("google_pay[display_preference][preference]=on"))
            .withRequestBody(notContaining("apple_pay")));
  }

  @Test
  void turnOn_leavesWalletsTheOwnerSwitchedOff() {
    stripeHas(settings("pmc_1", "\"pmc_parent\"", "on", "on", "off", "off"));

    assertThat(wallets.turnOn("acct_1")).isFalse();

    STRIPE.verify(0, postRequestedFor(anyUrl()));
  }

  @Test
  void turnOn_leavesTheSettingsForTheOwnersOwnWebsites() {
    stripeHas(settings("pmc_own", "null", "none", "off", "none", "off"));

    assertThat(wallets.turnOn("acct_1")).isFalse();

    STRIPE.verify(0, postRequestedFor(anyUrl()));
  }

  @Test
  void turnOn_whenStripeRefuses_isLoggedNotRaised() {
    STRIPE.stubFor(
        any(anyUrl())
            .willReturn(
                aResponse()
                    .withStatus(400)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"error":{"type":"invalid_request_error","message":"no"}}\
                        """)));

    assertThat(wallets.turnOn("acct_1")).isFalse();
  }

  private static void stripeHas(String settings) {
    STRIPE.stubFor(
        get(urlPathEqualTo(SETTINGS))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"object":"list","url":"/v1/payment_method_configurations",\
                        "has_more":false,"data":[%s]}\
                        """
                            .formatted(settings))));
    STRIPE.stubFor(
        post(urlPathEqualTo(SETTINGS + "/pmc_1"))
            .willReturn(
                aResponse().withHeader("Content-Type", "application/json").withBody(settings)));
  }

  private static String settings(
      String id,
      String parent,
      String apple,
      String appleShown,
      String google,
      String googleShown) {
    String body =
        """
        {"id":"%s","object":"payment_method_configuration","parent":%s,\
        "apple_pay":{"display_preference":{"preference":"%s","value":"%s"}},\
        "google_pay":{"display_preference":{"preference":"%s","value":"%s"}}}\
        """;
    return body.formatted(id, parent, apple, appleShown, google, googleShown);
  }
}

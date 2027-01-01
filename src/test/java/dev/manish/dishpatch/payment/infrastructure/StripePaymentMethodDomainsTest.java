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

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Payment method domains as they go to an in-process stub of Stripe's API (KAN-232). */
class StripePaymentMethodDomainsTest {

  private static final WireMockServer STRIPE =
      new WireMockServer(WireMockConfiguration.options().dynamicPort());

  private StripePaymentMethodDomains domains;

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
    domains = new StripePaymentMethodDomains(ConnectedAccounts.platform(STRIPE.baseUrl()));
  }

  @Test
  void register_sendsTheHostToTheConnectedAccount() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/payment_method_domains"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"id":"pmd_1","object":"payment_method_domain",\
                        "domain_name":"pasta.example","enabled":true}\
                        """)));

    assertThat(domains.register("acct_1", "pasta.example")).isTrue();

    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v1/payment_method_domains"))
            .withHeader("Stripe-Account", equalTo("acct_1"))
            .withHeader("Idempotency-Key", equalTo("account-acct_1-domain-pasta.example"))
            .withRequestBody(containing("domain_name=pasta.example")));
  }

  @Test
  void register_whenStripeRefuses_isLoggedNotRaised() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/payment_method_domains"))
            .willReturn(
                aResponse()
                    .withStatus(400)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"error":{"type":"invalid_request_error","message":"bad domain"}}\
                        """)));

    assertThat(domains.register("acct_1", "localhost")).isFalse();
  }

  @Test
  void register_whenStripeIsDown_isLoggedNotRaised() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/payment_method_domains"))
            .willReturn(
                aResponse()
                    .withStatus(500)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"error":{"type":"api_error","message":"down"}}\
                        """)));

    assertThat(domains.register("acct_1", "pasta.example")).isFalse();
  }

  @Test
  void registered_readsTheConnectedAccountsHosts() {
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/payment_method_domains"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"object":"list","url":"/v1/payment_method_domains","has_more":false,\
                        "data":[{"id":"pmd_1","object":"payment_method_domain",\
                        "domain_name":"pasta.example","enabled":true},\
                        {"id":"pmd_2","object":"payment_method_domain",\
                        "domain_name":"off.example","enabled":false}]}\
                        """)));

    assertThat(domains.registered("acct_1"))
        .hasValueSatisfying(
            hosts -> assertThat(hosts).containsExactlyInAnyOrder("pasta.example", "off.example"));

    STRIPE.verify(
        getRequestedFor(urlPathEqualTo("/v1/payment_method_domains"))
            .withHeader("Stripe-Account", equalTo("acct_1")));
  }

  @Test
  void registered_whenStripeIsDown_isEmpty() {
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/payment_method_domains"))
            .willReturn(
                aResponse()
                    .withStatus(500)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"error":{"type":"api_error","message":"down"}}\
                        """)));

    assertThat(domains.registered("acct_1")).isEmpty();
  }
}

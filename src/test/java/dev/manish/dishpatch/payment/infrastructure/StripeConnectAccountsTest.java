package dev.manish.dishpatch.payment.infrastructure;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.OnboardingLink;
import dev.manish.dishpatch.payment.domain.PaymentAccount.AccountStatus;
import dev.manish.dishpatch.payment.infrastructure.StripeConnectAccounts.NewAccount;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.TestData;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The Connect calls as they go over HTTP to an in-process stub of Stripe's API (KAN-214). */
class StripeConnectAccountsTest {

  private static final WireMockServer STRIPE =
      new WireMockServer(WireMockConfiguration.options().dynamicPort());
  private static final String SECRET_KEY = TestData.secret("sk_test_", 24);
  private static final String ACCOUNT_ID = TestData.secret("acct_", 16);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final UUID tenantId = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private StripeConnectAccounts accounts;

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
    StripePlatformProperties platform =
        new StripePlatformProperties(
            SECRET_KEY,
            TestData.secret("pk_test_", 24),
            TestData.secret("whsec_", 24),
            TestData.secret("whsec_", 24),
            null);
    StripeProperties properties =
        new StripeProperties(Duration.ofSeconds(5), Duration.ofSeconds(5), 0, STRIPE.baseUrl());
    accounts = new StripeConnectAccounts(new StripePlatform(platform, properties));
  }

  @Test
  void create_makesMerchantAccount_whereStripeCollectsFeesAndCarriesLosses_withTheFullDashboard() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v2/core/accounts"))
            .willReturn(
                json("{\"id\":\"%s\",\"object\":\"v2.core.account\"}".formatted(ACCOUNT_ID))));

    String id = accounts.create(new NewAccount(tenantId, location, "Main Street", "US", "USD"));

    assertThat(id).isEqualTo(ACCOUNT_ID);
    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v2/core/accounts"))
            .withHeader("Authorization", equalTo("Bearer %s".formatted(SECRET_KEY)))
            .withHeader(
                "Idempotency-Key", equalTo("location-%s-connect-account".formatted(location)))
            .withRequestBody(matchingJsonPath("$.dashboard", equalTo("full")))
            .withRequestBody(matchingJsonPath("$.display_name", equalTo("Main Street")))
            .withRequestBody(matchingJsonPath("$.identity.country", equalTo("us")))
            .withRequestBody(matchingJsonPath("$.defaults.currency", equalTo("usd")))
            .withRequestBody(
                matchingJsonPath("$.defaults.responsibilities.fees_collector", equalTo("stripe")))
            .withRequestBody(
                matchingJsonPath("$.defaults.responsibilities.losses_collector", equalTo("stripe")))
            .withRequestBody(
                matchingJsonPath(
                    "$.configuration.merchant.capabilities.card_payments.requested",
                    equalTo("true")))
            .withRequestBody(matchingJsonPath("$.metadata.tenant_id", equalTo(tenantId.toString())))
            .withRequestBody(
                matchingJsonPath("$.metadata.location_id", equalTo(location.toString()))));
  }

  @Test
  void onboardingLink_sendsOnlyTheFieldsStripeAccepts_withBothPages() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v2/core/account_links"))
            .willReturn(
                json(
                    """
                    {"object":"v2.core.account_link","account":"%s",\
                    "url":"https://connect.stripe.com/setup/e/abc",\
                    "expires_at":"2026-12-21T22:00:00.000Z"}\
                    """
                        .formatted(ACCOUNT_ID))));

    OnboardingLink link =
        accounts.onboardingLink(
            ACCOUNT_ID,
            URI.create("https://admin.example/payments?location=1"),
            URI.create("https://admin.example/payments/refresh?location=1"));

    assertThat(link.url()).hasToString("https://connect.stripe.com/setup/e/abc");
    assertThat(link.expiresAt()).hasToString("2026-12-21T22:00:00Z");
    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v2/core/account_links"))
            .withRequestBody(matchingJsonPath("$.account", equalTo(ACCOUNT_ID)))
            .withRequestBody(matchingJsonPath("$.use_case.type", equalTo("account_onboarding")))
            .withRequestBody(
                matchingJsonPath(
                    "$.use_case.account_onboarding.return_url",
                    equalTo("https://admin.example/payments?location=1")))
            .withRequestBody(
                matchingJsonPath(
                    "$.use_case.account_onboarding.refresh_url",
                    equalTo("https://admin.example/payments/refresh?location=1"))));
    // Stripe refuses any field it doesn't know (staging, Dec 24: "configurations"), so the
    // onboarding part holds exactly the two pages.
    String body =
        STRIPE
            .findAll(postRequestedFor(urlPathEqualTo("/v2/core/account_links")))
            .getFirst()
            .getBodyAsString();
    assertThat(JSON.readTree(body).path("use_case").path("account_onboarding").propertyNames())
        .containsExactlyInAnyOrder("return_url", "refresh_url");
  }

  @Test
  void status_readsChargesPayoutsAndWhatIsStillDue_pastDueFirst() {
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/accounts/%s".formatted(ACCOUNT_ID)))
            .willReturn(
                json(
                    """
                    {"id":"%s","object":"account","charges_enabled":false,\
                    "payouts_enabled":false,"details_submitted":true,\
                    "requirements":{"past_due":["external_account"],\
                    "currently_due":["external_account","tos_acceptance.date"]}}\
                    """
                        .formatted(ACCOUNT_ID))));

    assertThat(accounts.status(ACCOUNT_ID))
        .isEqualTo(
            new AccountStatus(
                false, false, true, List.of("external_account", "tos_acceptance.date")));
  }

  @Test
  void status_ofAnActiveAccount_withNothingDue() {
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/accounts/%s".formatted(ACCOUNT_ID)))
            .willReturn(
                json(
                    """
                    {"id":"%s","object":"account","charges_enabled":true,\
                    "payouts_enabled":true,"details_submitted":true}\
                    """
                        .formatted(ACCOUNT_ID))));

    assertThat(accounts.status(ACCOUNT_ID))
        .isEqualTo(new AccountStatus(true, true, true, List.of()));
  }

  @Test
  void stripeErrors_becomeProviderFailures() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v2/core/accounts"))
            .willReturn(
                aResponse()
                    .withStatus(500)
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"error\":{\"type\":\"api_error\",\"message\":\"down\"}}")));

    assertThatThrownBy(
            () -> accounts.create(new NewAccount(tenantId, location, "Main Street", "US", "USD")))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PaymentErrorCode.PAYMENT_PROVIDER_FAILED));
  }

  private static ResponseDefinitionBuilder json(String body) {
    return aResponse().withHeader("Content-Type", "application/json").withBody(body);
  }
}

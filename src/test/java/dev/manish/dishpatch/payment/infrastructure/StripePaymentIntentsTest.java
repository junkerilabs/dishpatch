package dev.manish.dishpatch.payment.infrastructure;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.notContaining;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.EnteredCard;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.Intent;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.NewIntent;
import dev.manish.dishpatch.pricing.CardFunding;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Duration;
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
  private static final String INTENT =
      """
      {"id":"pi_1","object":"payment_intent","amount":1250,"currency":"usd",\
      "status":"requires_payment_method","client_secret":"pi_1_secret_x"}\
      """;
  private static final String MISSING =
      """
      {"error":{"type":"invalid_request_error","code":"resource_missing",\
      "message":"No such object"}}\
      """;

  private static final Duration SHORT = Duration.ofSeconds(1);

  private final UUID tenantId = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private final UUID order = UUID.randomUUID();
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
    intents =
        new StripePaymentIntents(
            new StripeClients(
                ConnectedAccounts.platform(STRIPE.baseUrl()),
                ConnectedAccounts.holding(
                    ConnectedAccounts.charging(location, ConnectedAccounts.ACCOUNT_ID)),
                mock(PaymentRepository.class)));
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void create_sendsTheTotalInCentsToTheConnectedAccount_withTheOrderInTheMetadata() {
    STRIPE.stubFor(post(urlPathEqualTo("/v1/payment_intents")).willReturn(json(INTENT)));

    Intent intent =
        intents.create(
            new NewIntent(
                tenantId,
                order,
                location,
                "MS-7",
                Money.of("12.50", "USD"),
                Money.of("1.00", "USD"),
                false),
            "key-1");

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
            .withHeader(
                "Authorization", equalTo("Bearer %s".formatted(ConnectedAccounts.SECRET_KEY)))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID))
            .withRequestBody(containing("amount=1250"))
            .withRequestBody(containing("application_fee_amount=100"))
            .withRequestBody(containing("currency=usd"))
            .withRequestBody(containing("automatic_payment_methods[enabled]=true"))
            .withRequestBody(containing("metadata[orderId]=%s".formatted(order)))
            .withRequestBody(containing("metadata[tenantId]=%s".formatted(tenantId)))
            .withRequestBody(containing("metadata[locationId]=%s".formatted(location))));
  }

  /** Stripe refuses a publishable key's confirmation of a manual intent (KAN-330). */
  @Test
  void create_forAnOrderThatMaySurchargeItsCard_letsOnlyTheServerConfirm() {
    STRIPE.stubFor(post(urlPathEqualTo("/v1/payment_intents")).willReturn(json(INTENT)));

    intents.create(
        new NewIntent(
            tenantId,
            order,
            location,
            "MS-7",
            Money.of("12.50", "USD"),
            Money.of("1.00", "USD"),
            true),
        "key-3");

    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v1/payment_intents"))
            .withHeader("Idempotency-Key", equalTo("key-3"))
            .withRequestBody(containing("confirmation_method=manual"))
            .withRequestBody(containing("allowed_payment_method_types[0]=card"))
            .withRequestBody(notContaining("automatic_payment_methods")));
  }

  @Test
  void confirmApproved_chargesTheCardAlreadyPriced_withoutNewCardOrAmount() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/payment_intents/pi_1/confirm"))
            .willReturn(json(INTENT.replace("requires_payment_method", "succeeded"))));

    Intent intent = intents.confirmApproved(location, "pi_1", "key-4");

    assertThat(intent.status()).isEqualTo(PaymentStatus.SUCCEEDED);
    STRIPE.verify(0, postRequestedFor(urlPathEqualTo("/v1/payment_intents/pi_1")));
    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v1/payment_intents/pi_1/confirm"))
            .withHeader("Idempotency-Key", equalTo("key-4"))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID))
            .withRequestBody(notContaining("confirmation_token")));
  }

  @Test
  void create_withNoDishpatchFee_sendsNoApplicationFee() {
    STRIPE.stubFor(post(urlPathEqualTo("/v1/payment_intents")).willReturn(json(INTENT)));

    intents.create(
        new NewIntent(
            tenantId,
            order,
            location,
            "MS-7",
            Money.of("12.50", "USD"),
            Money.of("0.00", "USD"),
            false),
        "key-2");

    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v1/payment_intents"))
            .withHeader("Idempotency-Key", equalTo("key-2"))
            .withRequestBody(notContaining("application_fee_amount")));
  }

  @Test
  void retrieve_readsTheLatestStatus() {
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/payment_intents/pi_1"))
            .willReturn(json(INTENT.replace("requires_payment_method", "succeeded"))));

    assertThat(intents.retrieve(location, "pi_1"))
        .hasValueSatisfying(
            intent -> assertThat(intent.status()).isEqualTo(PaymentStatus.SUCCEEDED));
    STRIPE.verify(
        getRequestedFor(urlPathEqualTo("/v1/payment_intents/pi_1"))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID)));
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
    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v1/payment_intents/pi_1/cancel"))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID)));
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
            new NewIntent(
                tenantId,
                order,
                location,
                "MS-7",
                Money.of("1.00", "USD"),
                Money.of("0.00", "USD"),
                false),
            "k"));
    assertProviderFailure(() -> intents.retrieve(location, "pi_1"));
    assertProviderFailure(() -> intents.cancel(location, "pi_1"));
  }

  @Test
  void card_readsTheCardOfTheConfirmationToken_andUnknownWhenItIsNoCard() {
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/confirmation_tokens/ctoken_credit"))
            .willReturn(
                json(
                    token(
                        "ctoken_credit",
                        "{\"type\":\"card\",\"card\":{\"funding\":\"credit\"}}"))));
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/confirmation_tokens/ctoken_bank"))
            .willReturn(json(token("ctoken_bank", "{\"type\":\"us_bank_account\"}"))));

    assertThat(intents.card(location, "ctoken_credit"))
        .isEqualTo(new EnteredCard(CardFunding.CREDIT, false));
    assertThat(intents.card(location, "ctoken_bank"))
        .isEqualTo(new EnteredCard(CardFunding.UNKNOWN, false));
    STRIPE.verify(
        getRequestedFor(urlPathEqualTo("/v1/confirmation_tokens/ctoken_credit"))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID)));
  }

  @Test
  void confirm_setsTheAmount_thenConfirmsWithTheToken_underKeysThatFollowTheAmount() {
    STRIPE.stubFor(post(urlPathEqualTo("/v1/payment_intents/pi_1")).willReturn(json(INTENT)));
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/payment_intents/pi_1/confirm"))
            .willReturn(json(INTENT.replace("requires_payment_method", "requires_action"))));

    Intent intent =
        intents.confirm(
            location, "pi_1", Money.of("12.86", "USD"), "ctoken_1", Optional.empty(), "key-1");

    assertThat(intent.status()).isEqualTo(PaymentStatus.REQUIRES_ACTION);
    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v1/payment_intents/pi_1"))
            .withHeader("Idempotency-Key", equalTo("key-1-amount-1286"))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID))
            .withRequestBody(containing("amount=1286")));
    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v1/payment_intents/pi_1/confirm"))
            .withHeader("Idempotency-Key", equalTo("key-1"))
            .withRequestBody(containing("confirmation_token=ctoken_1")));
  }

  @Test
  void savedCards_andCardsToSave_areToldApart_andPaidForTheirCustomer() {
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/confirmation_tokens/ctoken_saved"))
            .willReturn(
                json(
                    token(
                        "ctoken_saved",
                        """
                        {"type":"card","customer":"cus_1","card":{"funding":"debit"}}\
                        """))));
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/confirmation_tokens/ctoken_save"))
            .willReturn(
                json(
                    """
                    {"id":"ctoken_save","object":"confirmation_token",\
                    "setup_future_usage":"on_session",\
                    "payment_method_preview":{"type":"card","card":{"funding":"credit"}}}\
                    """)));
    STRIPE.stubFor(post(urlPathEqualTo("/v1/payment_intents/pi_1")).willReturn(json(INTENT)));
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/payment_intents/pi_1/confirm")).willReturn(json(INTENT)));

    assertThat(intents.card(location, "ctoken_saved"))
        .isEqualTo(new EnteredCard(CardFunding.DEBIT, true));
    assertThat(intents.card(location, "ctoken_save"))
        .isEqualTo(new EnteredCard(CardFunding.CREDIT, true));
    intents.confirm(
        location, "pi_1", Money.of("12.50", "USD"), "ctoken_saved", Optional.of("cus_1"), "key-1");

    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v1/payment_intents/pi_1"))
            .withRequestBody(containing("customer=cus_1")));
  }

  @Test
  void declinedCards_andRefusedTokens_areTheCustomersToEnterAgain() {
    STRIPE.stubFor(post(urlPathEqualTo("/v1/payment_intents/pi_1")).willReturn(json(INTENT)));
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/payment_intents/pi_1/confirm"))
            .willReturn(
                error(
                    402,
                    "{\"error\":{\"type\":\"card_error\",\"code\":\"card_declined\","
                        + "\"message\":\"Your card was declined.\"}}")));
    STRIPE.stubFor(post(urlPathEqualTo("/v1/payment_intents/pi_2")).willReturn(json(INTENT)));
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/payment_intents/pi_2/confirm"))
            .willReturn(
                error(
                    400,
                    "{\"error\":{\"type\":\"invalid_request_error\","
                        + "\"param\":\"confirmation_token\",\"message\":\"expired\"}}")));
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/confirmation_tokens/ctoken_gone")).willReturn(error(404, MISSING)));

    assertCardRefused(() ->
        intents.confirm(
            location, "pi_1", Money.of("1.00", "USD"), "ctoken_1", Optional.empty(), "k1"));
    assertCardRefused(() ->
        intents.confirm(
            location, "pi_2", Money.of("1.00", "USD"), "ctoken_2", Optional.empty(), "k2"));
    assertCardRefused(() -> intents.card(location, "ctoken_gone"));
    assertCardRefused(() -> intents.confirmApproved(location, "pi_1", "k3"));
  }

  @Test
  void confirmingIntentsTheAccountNoLongerHas_isProviderFailure_notRefusedCard() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/payment_intents/pi_gone")).willReturn(error(404, MISSING)));
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/confirmation_tokens/ctoken_1"))
            .willReturn(error(500, "{\"error\":{\"type\":\"api_error\",\"message\":\"down\"}}")));

    assertProviderFailure(() ->
        intents.confirm(
            location, "pi_gone", Money.of("1.00", "USD"), "ctoken_1", Optional.empty(), "k"));
    assertProviderFailure(() -> intents.card(location, "ctoken_1"));
    assertProviderFailure(() -> intents.confirmApproved(location, "pi_gone", "k3"));
  }

  @Test
  void confirmedWith_saysWhetherTheTokenConfirmedThisPayment() {
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/confirmation_tokens/ctoken_used"))
            .willReturn(json(token("ctoken_used", "null,\"payment_intent\":\"pi_1\""))));
    STRIPE.stubFor(
        get(urlPathEqualTo("/v1/confirmation_tokens/ctoken_new"))
            .willReturn(json(token("ctoken_new", "null"))));

    assertThat(intents.confirmedWith(location, "pi_1", "ctoken_used")).isTrue();
    assertThat(intents.confirmedWith(location, "pi_2", "ctoken_used")).isFalse();
    assertThat(intents.confirmedWith(location, "pi_1", "ctoken_new")).isFalse();
  }

  private static String token(String id, String preview) {
    return "{\"id\":\"%s\",\"object\":\"confirmation_token\",\"payment_method_preview\":%s}"
        .formatted(id, preview);
  }

  private static ResponseDefinitionBuilder error(int status, String body) {
    return aResponse()
        .withStatus(status)
        .withHeader("Content-Type", "application/json")
        .withBody(body);
  }

  private static void assertCardRefused(Runnable call) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(PaymentErrorCode.PAYMENT_CARD_REFUSED));
  }

  @Test
  void slowStripe_isCutOffAtTheReadTimeout_asProviderFailure() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/payment_intents")).willReturn(json(INTENT).withFixedDelay(3_000)));
    StripePaymentIntents impatient =
        intents(new StripeProperties(SHORT, Duration.ofMillis(300), 0, STRIPE.baseUrl()));
    long started = System.nanoTime();

    assertProviderFailure(() ->
        impatient.create(
            new NewIntent(
                tenantId,
                order,
                location,
                "MS-7",
                Money.of("1.00", "USD"),
                Money.of("0.00", "USD"),
                false),
            "k"));
    // Not before the 300 ms read timeout, so a failure for another reason can't pass, and well
    // before the 3 s answer.
    assertThat(Duration.ofNanos(System.nanoTime() - started))
        .isBetween(Duration.ofMillis(250), Duration.ofSeconds(2));
  }

  @Test
  void stripeAskingForRetry_isRetried_withTheSameIdempotencyKey() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/payment_intents"))
            .inScenario("retry")
            .whenScenarioStateIs(Scenario.STARTED)
            .willReturn(
                aResponse()
                    .withStatus(503)
                    .withHeader("Content-Type", "application/json")
                    .withHeader("Stripe-Should-Retry", "true")
                    .withBody("{\"error\":{\"type\":\"api_error\",\"message\":\"busy\"}}"))
            .willSetStateTo("answered"));
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/payment_intents"))
            .inScenario("retry")
            .whenScenarioStateIs("answered")
            .willReturn(json(INTENT)));
    StripePaymentIntents retrying =
        intents(new StripeProperties(SHORT, Duration.ofSeconds(5), 1, STRIPE.baseUrl()));

    Intent intent =
        retrying.create(
            new NewIntent(
                tenantId,
                order,
                location,
                "MS-7",
                Money.of("12.50", "USD"),
                Money.of("0.00", "USD"),
                false),
            "key-9");

    assertThat(intent.id()).isEqualTo("pi_1");
    STRIPE.verify(
        2,
        postRequestedFor(urlPathEqualTo("/v1/payment_intents"))
            .withHeader("Idempotency-Key", equalTo("key-9")));
  }

  @Test
  void checkout_usesThePlatformKeyWithTheConnectedAccount() {
    assertThat(intents.publishableKey(location)).isEqualTo(ConnectedAccounts.PUBLISHABLE_KEY);
    assertThat(intents.accountId(location)).isEqualTo(ConnectedAccounts.ACCOUNT_ID);
  }

  private StripePaymentIntents intents(StripeProperties properties) {
    return new StripePaymentIntents(
        new StripeClients(
            ConnectedAccounts.platformWith(properties),
            ConnectedAccounts.holding(
                ConnectedAccounts.charging(location, ConnectedAccounts.ACCOUNT_ID)),
            mock(PaymentRepository.class)));
  }

  private static ResponseDefinitionBuilder json(String body) {
    return aResponse().withHeader("Content-Type", "application/json").withBody(body);
  }

  @Test
  void anAmountBelowStripesMinimum_isTheOrdersProblem_notTheProviders() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/payment_intents"))
            .willReturn(
                aResponse()
                    .withStatus(400)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"error":{"type":"invalid_request_error","code":"amount_too_small",\
                        "message":"Amount must be at least $0.50 usd"}}\
                        """)));

    assertThatThrownBy(() ->
            intents.create(
                new NewIntent(
                    tenantId,
                    order,
                    location,
                    "MS-7",
                    Money.of("0.40", "USD"),
                    Money.of("0.00", "USD"),
                    false),
                "k"))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(PaymentErrorCode.PAYMENT_AMOUNT_TOO_SMALL));
  }

  private static void assertProviderFailure(Runnable call) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(PaymentErrorCode.PAYMENT_PROVIDER_FAILED));
  }
}

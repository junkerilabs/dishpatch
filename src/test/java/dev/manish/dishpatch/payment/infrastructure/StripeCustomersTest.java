package dev.manish.dishpatch.payment.infrastructure;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.notContaining;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.CardForm;
import dev.manish.dishpatch.payment.domain.SavedCard;
import dev.manish.dishpatch.payment.domain.SavedCardSession;
import dev.manish.dishpatch.payment.infrastructure.StripeClients.StripeAccount;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The saved card calls as they go over HTTP, against an in-process stub of Stripe's API. */
class StripeCustomersTest {

  private static final WireMockServer STRIPE =
      new WireMockServer(WireMockConfiguration.options().dynamicPort());
  private static final String VISA =
      """
      {"id":"pm_1","object":"payment_method","type":"card",\
      "card":{"brand":"visa","last4":"4242","exp_month":12,"exp_year":2030}}\
      """;
  private static final String ERROR =
      """
      {"error":{"type":"invalid_request_error","code":"%s","message":"No such object"}}\
      """;
  private static final String CARDS = "/v1/customers/cus_1/payment_methods";

  private final StripeCustomers customers = new StripeCustomers();
  private StripeAccount account;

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
    account =
        new StripeAccount(
            ConnectedAccounts.platform(STRIPE.baseUrl()).client(),
            ConnectedAccounts.ACCOUNT_ID,
            ConnectedAccounts.PUBLISHABLE_KEY);
  }

  @Test
  void create_makesTheCustomerOnTheConnectedAccount_withoutNameOrEmail() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/customers"))
            .willReturn(json("{\"id\":\"cus_1\",\"object\":\"customer\"}")));
    UUID tenant = UUID.randomUUID();
    UUID user = UUID.randomUUID();

    assertThat(customers.create(account, tenant, user, "key-1")).isEqualTo("cus_1");

    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v1/customers"))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID))
            .withHeader("Idempotency-Key", equalTo("key-1"))
            .withRequestBody(containing("metadata[tenantId]=%s".formatted(tenant)))
            .withRequestBody(containing("metadata[userId]=%s".formatted(user)))
            .withRequestBody(notContaining("email"))
            .withRequestBody(notContaining("name=")));
  }

  @Test
  void aSession_offersSavingAndReusingCards_whileTheCustomerIsThere() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/customer_sessions"))
            .willReturn(
                json(
                    """
                    {"object":"customer_session","client_secret":"cuss_secret",\
                    "expires_at":1798286400}\
                    """)));

    SavedCardSession session = customers.openSession(account, "cus_1", CardForm.WEB).orElseThrow();

    assertThat(session.clientSecret()).isEqualTo("cuss_secret");
    assertThat(session.expiresAt()).isEqualTo(Instant.ofEpochSecond(1_798_286_400));
    assertThat(session.toString()).doesNotContain("cuss_secret");
    String features = "components[payment_element][features]";
    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v1/customer_sessions"))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID))
            .withRequestBody(containing("customer=cus_1"))
            .withRequestBody(containing("components[payment_element][enabled]=true"))
            .withRequestBody(containing("%s[payment_method_redisplay]=enabled".formatted(features)))
            .withRequestBody(containing("%s[payment_method_save]=enabled".formatted(features)))
            .withRequestBody(
                containing("%s[payment_method_save_usage]=on_session".formatted(features)))
            .withRequestBody(containing("%s[payment_method_remove]=enabled".formatted(features)))
            .withRequestBody(notContaining("mobile_payment_element")));
  }

  @Test
  void aSessionForTheApp_offersTheSameInThePhonesForm_andInNoOther() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/customer_sessions"))
            .willReturn(
                json(
                    """
                    {"object":"customer_session","client_secret":"cuss_app",\
                    "expires_at":1798286400}\
                    """)));

    assertThat(customers.openSession(account, "cus_1", CardForm.APP).orElseThrow().clientSecret())
        .isEqualTo("cuss_app");

    String features = "components[mobile_payment_element][features]";
    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v1/customer_sessions"))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID))
            .withRequestBody(containing("customer=cus_1"))
            .withRequestBody(containing("components[mobile_payment_element][enabled]=true"))
            .withRequestBody(containing("%s[payment_method_redisplay]=enabled".formatted(features)))
            .withRequestBody(containing("%s[payment_method_save]=enabled".formatted(features)))
            .withRequestBody(containing("%s[payment_method_remove]=enabled".formatted(features)))
            .withRequestBody(notContaining("components[payment_element]")));
  }

  @Test
  void aSetup_isForCards_thatTheCustomerUsesThemselves() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/setup_intents"))
            .willReturn(
                json(
                    """
                    {"id":"seti_1","object":"setup_intent","client_secret":"seti_1_secret"}\
                    """)));

    assertThat(customers.startSetup(account, "cus_1")).contains("seti_1_secret");

    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v1/setup_intents"))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID))
            .withRequestBody(containing("customer=cus_1"))
            .withRequestBody(containing("usage=on_session"))
            .withRequestBody(containing("allowed_payment_method_types[0]=card")));
  }

  @Test
  void cards_showWhatTheirOwnerRecognizes() {
    STRIPE.stubFor(
        get(urlPathEqualTo(CARDS))
            .willReturn(
                json("{\"object\":\"list\",\"data\":[%s],\"has_more\":false}".formatted(VISA))));

    List<SavedCard> cards = customers.cards(account, "cus_1");

    assertThat(cards).containsExactly(new SavedCard("pm_1", "visa", "4242", 12L, 2030L, true));
    assertThat(cards.getFirst().toString()).doesNotContain("4242");
    STRIPE.verify(
        getRequestedFor(urlPathEqualTo(CARDS))
            .withQueryParam("type", equalTo("card"))
            .withQueryParam("expand[0]", equalTo("data.customer"))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID)));
  }

  @Test
  void cards_markTheOneTheCustomerChose_orTheNewestWhenThatOneIsGone() {
    assertThat(defaultsWhenChosen("pm_2")).containsExactly(false, true);
    assertThat(defaultsWhenChosen("pm_removed")).containsExactly(true, false);
  }

  private List<Boolean> defaultsWhenChosen(String cardId) {
    String card =
        """
        {"id":"%s","object":"payment_method","type":"card",\
        "card":{"brand":"visa","last4":"4242","exp_month":12,"exp_year":2030},\
        "customer":{"id":"cus_1","object":"customer",\
        "invoice_settings":{"default_payment_method":"%s"}}}\
        """;
    STRIPE.stubFor(
        get(urlPathEqualTo(CARDS))
            .willReturn(
                json(
                    "{\"object\":\"list\",\"data\":[%s,%s],\"has_more\":false}"
                        .formatted(
                            card.formatted("pm_1", cardId), card.formatted("pm_2", cardId)))));
    return customers.cards(account, "cus_1").stream().map(SavedCard::isDefault).toList();
  }

  @Test
  void makeDefault_isKeptOnTheCustomerAtStripe_forTheirOwnCardOnly() {
    STRIPE.stubFor(get(urlPathEqualTo("%s/pm_1".formatted(CARDS))).willReturn(json(VISA)));
    STRIPE.stubFor(get(urlPathEqualTo("%s/pm_other".formatted(CARDS))).willReturn(missing()));
    STRIPE.stubFor(
        post(urlPathEqualTo("/v1/customers/cus_1"))
            .willReturn(json("{\"id\":\"cus_1\",\"object\":\"customer\"}")));

    assertThat(customers.makeDefault(account, "cus_1", "pm_other")).isFalse();
    assertThat(customers.makeDefault(account, "cus_1", "pm_1")).isTrue();

    STRIPE.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/customers/cus_1"))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID))
            .withRequestBody(containing("invoice_settings[default_payment_method]=pm_1")));
  }

  @Test
  void remove_detachesOnlyTheCustomersOwnCard() {
    STRIPE.stubFor(get(urlPathEqualTo("%s/pm_1".formatted(CARDS))).willReturn(json(VISA)));
    STRIPE.stubFor(get(urlPathEqualTo("%s/pm_other".formatted(CARDS))).willReturn(missing()));
    STRIPE.stubFor(post(urlPathEqualTo("/v1/payment_methods/pm_1/detach")).willReturn(json(VISA)));

    assertThat(customers.remove(account, "cus_1", "pm_1")).isTrue();
    assertThat(customers.remove(account, "cus_1", "pm_other")).isFalse();

    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/v1/payment_methods/pm_1/detach"))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID)));
    STRIPE.verify(0, postRequestedFor(urlPathEqualTo("/v1/payment_methods/pm_other/detach")));
  }

  @Test
  void delete_removesTheCustomerFromTheConnectedAccount() {
    STRIPE.stubFor(
        delete(urlPathEqualTo("/v1/customers/cus_1"))
            .willReturn(json("{\"id\":\"cus_1\",\"object\":\"customer\",\"deleted\":true}")));

    customers.delete(account, "cus_1");

    STRIPE.verify(
        deleteRequestedFor(urlPathEqualTo("/v1/customers/cus_1"))
            .withHeader("Stripe-Account", equalTo(ConnectedAccounts.ACCOUNT_ID)));
  }

  @Test
  void delete_isDone_whenTheCustomerIsGone_orTheAccountDisconnected() {
    STRIPE.stubFor(delete(urlPathEqualTo("/v1/customers/cus_gone")).willReturn(missing()));
    STRIPE.stubFor(
        delete(urlPathEqualTo("/v1/customers/cus_out_of_reach"))
            .willReturn(json(ERROR.formatted("account_invalid")).withStatus(403)));

    assertThatCode(() -> customers.delete(account, "cus_gone")).doesNotThrowAnyException();
    assertThatCode(() -> customers.delete(account, "cus_out_of_reach")).doesNotThrowAnyException();
  }

  @Test
  void aCustomerTheAccountNoLongerHas_readsAsEmpty() {
    STRIPE.stubFor(any(anyUrl()).willReturn(missing()));

    assertThat(customers.openSession(account, "cus_1", CardForm.WEB)).isEmpty();
    assertThat(customers.startSetup(account, "cus_1")).isEmpty();
    assertThat(customers.cards(account, "cus_1")).isEmpty();
  }

  @Test
  void anyOtherFailure_isTheProviders() {
    STRIPE.stubFor(
        any(anyUrl())
            .willReturn(
                json("{\"error\":{\"type\":\"api_error\",\"message\":\"down\"}}").withStatus(500)));

    providerFailed(() -> customers.create(account, UUID.randomUUID(), UUID.randomUUID(), "k"));
    providerFailed(() -> customers.openSession(account, "cus_1", CardForm.WEB));
    providerFailed(() -> customers.startSetup(account, "cus_1"));
    providerFailed(() -> customers.cards(account, "cus_1"));
    providerFailed(() -> customers.remove(account, "cus_1", "pm_1"));
    providerFailed(() -> customers.makeDefault(account, "cus_1", "pm_1"));
    providerFailed(() -> customers.delete(account, "cus_1"));
  }

  private static ResponseDefinitionBuilder missing() {
    return json(ERROR.formatted("resource_missing")).withStatus(404);
  }

  private static ResponseDefinitionBuilder json(String body) {
    return aResponse().withHeader("Content-Type", "application/json").withBody(body);
  }

  private static void providerFailed(ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PaymentErrorCode.PAYMENT_PROVIDER_FAILED));
  }
}

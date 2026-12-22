package dev.manish.dishpatch.payment.infrastructure;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.support.TestData;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.util.UriComponentsBuilder;

/** Stripe Connect OAuth as it goes over HTTP to an in-process stub of Stripe (KAN-220). */
class StripeAuthorizationTest {

  private static final WireMockServer STRIPE =
      new WireMockServer(WireMockConfiguration.options().dynamicPort());
  private static final String SECRET_KEY = TestData.secret("sk_test_", 24);
  private static final URI REDIRECT =
      URI.create("https://admin.example/settings/payments/connected");

  private StripeAuthorization authorization;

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
    authorization = new StripeAuthorization(platform("ca_test_dishpatch"));
  }

  @Test
  void authorizeUrl_asksForReadWriteWithTheStateAndRedirect() {
    URI page = authorization.authorizeUrl("state-1", REDIRECT);

    assertThat(page.getHost()).isEqualTo("connect.stripe.com");
    assertThat(page.getPath()).isEqualTo("/oauth/authorize");
    var query = UriComponentsBuilder.fromUri(page).build().getQueryParams();
    assertThat(query.getFirst("client_id")).isEqualTo("ca_test_dishpatch");
    assertThat(query.getFirst("response_type")).isEqualTo("code");
    assertThat(query.getFirst("scope")).isEqualTo("read_write");
    assertThat(query.getFirst("state")).isEqualTo("state-1");
    assertThat(query.getFirst("redirect_uri")).contains("admin.example");
  }

  @Test
  void authorizeUrl_withoutConnectClientId_isNotConfigured() {
    StripeAuthorization unset = new StripeAuthorization(platform(null));

    assertRefused(
        () -> unset.authorizeUrl("state-1", REDIRECT), PaymentErrorCode.PAYMENTS_NOT_CONFIGURED);
  }

  @Test
  void exchange_keepsOnlyTheAccountId() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/oauth/token"))
            .willReturn(
                json(
                    200,
                    """
                    {"access_token":"sk_test_never_kept","livemode":false,"scope":"read_write",\
                    "stripe_user_id":"acct_1Existing","token_type":"bearer"}\
                    """)));

    assertThat(authorization.exchange("ac_code")).isEqualTo("acct_1Existing");
    STRIPE.verify(
        postRequestedFor(urlPathEqualTo("/oauth/token"))
            .withHeader("Authorization", equalTo("Bearer %s".formatted(SECRET_KEY)))
            .withRequestBody(containing("grant_type=authorization_code"))
            .withRequestBody(containing("code=ac_code")));
  }

  @Test
  void exchange_ofAnExpiredOrUsedCode_isRefused() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/oauth/token"))
            .willReturn(
                json(
                    400,
                    """
                    {"error":"invalid_grant","error_description":"Authorization code expired"}\
                    """)));

    assertRefused(() -> authorization.exchange("ac_old"), PaymentErrorCode.PAYMENT_CONNECT_REFUSED);
  }

  @Test
  void exchange_whenStripeFails_isProviderFailure() {
    STRIPE.stubFor(
        post(urlPathEqualTo("/oauth/token"))
            .willReturn(json(500, "{\"error\":{\"type\":\"api_error\",\"message\":\"down\"}}")));

    assertRefused(
        () -> authorization.exchange("ac_code"), PaymentErrorCode.PAYMENT_PROVIDER_FAILED);
  }

  private static StripePlatform platform(String connectClientId) {
    return new StripePlatform(
        new StripePlatformProperties(
            SECRET_KEY,
            TestData.secret("pk_test_", 24),
            TestData.secret("whsec_", 24),
            TestData.secret("whsec_", 24),
            connectClientId),
        new StripeProperties(
            Duration.ofSeconds(5),
            Duration.ofSeconds(5),
            0,
            Duration.ofMinutes(5),
            STRIPE.baseUrl()));
  }

  private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder json(
      int status, String body) {
    return aResponse()
        .withStatus(status)
        .withHeader("Content-Type", "application/json")
        .withBody(body);
  }

  private static void assertRefused(Runnable call, ErrorCode code) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            DomainException.class, error -> assertThat(error.code()).isEqualTo(code));
  }
}

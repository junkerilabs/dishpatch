package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.StorefrontHosts;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.method.HandlerMethod;
import tools.jackson.databind.json.JsonMapper;

class TurnstileInterceptorTest {

  private final TurnstileClient cloudflare = mock(TurnstileClient.class);
  private final StorefrontHosts storefronts = mock(StorefrontHosts.class);

  @Test
  void cloudflareUnreachable_failOpen_letsTheRequestThrough() throws Exception {
    given(cloudflare.siteverify(any())).willThrow(new ResourceAccessException("connect timed out"));

    assertThat(interceptor(true).preHandle(withToken(), new MockHttpServletResponse(), handler()))
        .isTrue();
  }

  @Test
  void cloudflareUnreachable_failClosed_answers503() throws Exception {
    given(cloudflare.siteverify(any())).willThrow(new ResourceAccessException("connect timed out"));

    assertThatThrownBy(() ->
            interceptor(false).preHandle(withToken(), new MockHttpServletResponse(), handler()))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.SERVICE_UNAVAILABLE));
  }

  @Test
  void guestCheckout_needsToken_onlyWhenSwitchedOn_andNeverFromCustomer() throws Exception {
    HandlerMethod checkout =
        new HandlerMethod(new Endpoints(), Endpoints.class.getMethod("checkout"));
    MockHttpServletRequest guest = new MockHttpServletRequest();
    MockHttpServletRequest customer = new MockHttpServletRequest();
    customer.setUserPrincipal(() -> "customer");

    assertThat(interceptor(false, false).preHandle(guest, new MockHttpServletResponse(), checkout))
        .isTrue();
    assertThat(
            interceptor(false, true).preHandle(customer, new MockHttpServletResponse(), checkout))
        .isTrue();
    assertThatThrownBy(() ->
            interceptor(false, true).preHandle(guest, new MockHttpServletResponse(), checkout))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(SecurityErrorCode.TURNSTILE_REQUIRED));
  }

  @ParameterizedTest
  @CsvSource({"signIn, sign-in, true, false", "operatorSignIn, operator-sign-in, false, true"})
  void signIn_needsTokenFromTheFirstTry_onlyWithItsOwnSwitch(
      String name, String action, boolean everySignIn, boolean operatorSignIn) throws Exception {
    HandlerMethod signIn = new HandlerMethod(new Endpoints(), Endpoints.class.getMethod(name));
    MockHttpServletRequest withoutToken = new MockHttpServletRequest();
    given(cloudflare.siteverify(any())).willReturn(made("app.example.com", action));
    // The other sign-in's switch changes nothing here.
    TurnstileInterceptor off = interceptor(false, false, operatorSignIn, everySignIn);
    TurnstileInterceptor on = interceptor(false, false, everySignIn, operatorSignIn);

    assertThat(off.preHandle(withoutToken, new MockHttpServletResponse(), signIn)).isTrue();
    assertThat(off.preHandle(withToken(), new MockHttpServletResponse(), signIn)).isTrue();
    verify(cloudflare, never()).siteverify(any());

    assertThat(on.preHandle(withToken(), new MockHttpServletResponse(), signIn)).isTrue();
    assertThatThrownBy(() -> on.preHandle(withoutToken, new MockHttpServletResponse(), signIn))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(SecurityErrorCode.TURNSTILE_REQUIRED));
  }

  @Test
  void unmarkedHandler_isNotChecked() throws Exception {
    HandlerMethod open = new HandlerMethod(new Endpoints(), Endpoints.class.getMethod("open"));

    assertThat(
            interceptor(false)
                .preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(), open))
        .isTrue();
  }

  @Test
  void token_madeOnAnotherSite_isRefused() throws Exception {
    assertThat(passes(made("app.example.com", "sign-up"))).isTrue();
    assertThat(passes(made("evil.example.net", "sign-up"))).isFalse();
    assertThat(passes(made(null, "sign-up"))).isFalse();
  }

  @Test
  @SuppressWarnings("try")
  void token_madeOnTheRestaurantsOwnDomain_passes_andNotOnAnotherRestaurants() throws Exception {
    UUID tenant = UUID.randomUUID();
    given(storefronts.hosts(tenant)).willReturn(List.of("momo.example.org"));

    try (TenantContext.Scope scope = TenantContext.open(tenant)) {
      assertThat(passes(made("momo.example.org", "sign-up"))).isTrue();
    }
    try (TenantContext.Scope scope = TenantContext.open(UUID.randomUUID())) {
      assertThat(passes(made("momo.example.org", "sign-up"))).isFalse();
    }
  }

  @Test
  void token_madeForAnotherForm_isRefused_andOneWithNoActionPasses() throws Exception {
    assertThat(passes(made("app.example.com", "contact-message"))).isFalse();
    assertThat(passes(made("app.example.com", ""))).isTrue();
    assertThat(passes(made("app.example.com", null))).isTrue();
  }

  @Test
  void token_withNoAction_isRefusedOnceFormsNameThemselves() throws Exception {
    assertThat(passes(made("app.example.com", "sign-up"), true)).isTrue();
    assertThat(passes(made("app.example.com", "contact-message"), true)).isFalse();
    assertThat(passes(made("app.example.com", ""), true)).isFalse();
    assertThat(passes(made("app.example.com", null), true)).isFalse();
  }

  @Test
  void verdict_readsCloudflaresAnswer() {
    String answer =
        """
        {"success":false,"challenge_ts":"2026-12-19T16:00:00.000Z","hostname":"example.com",
         "error-codes":["invalid-input-response"],"action":"login","cdata":""}
        """;

    TurnstileClient.Verdict verdict =
        JsonMapper.shared().readValue(answer, TurnstileClient.Verdict.class);

    assertThat(verdict.success()).isFalse();
    assertThat(verdict.errorCodes()).containsExactly("invalid-input-response");
    assertThat(verdict.hostname()).isEqualTo("example.com");
    assertThat(verdict.action()).isEqualTo("login");
  }

  @Test
  void siteverify_keepsTheSecretOutOfToString() {
    String secret = TestData.secret("", 40);
    TurnstileClient.Siteverify siteverify =
        new TurnstileClient.Siteverify(secret, TestData.secret("", 40), TestData.ipv4());

    assertThat(siteverify.toString()).doesNotContain(secret);
  }

  private TurnstileInterceptor interceptor(boolean failOpen) {
    return interceptor(failOpen, false);
  }

  private TurnstileInterceptor interceptor(boolean failOpen, boolean guestCheckout) {
    return interceptor(failOpen, guestCheckout, false, false);
  }

  private TurnstileInterceptor interceptor(
      boolean failOpen, boolean guestCheckout, boolean everySignIn, boolean operatorSignIn) {
    return interceptor(failOpen, guestCheckout, everySignIn, operatorSignIn, false);
  }

  private TurnstileInterceptor interceptor(
      boolean failOpen,
      boolean guestCheckout,
      boolean everySignIn,
      boolean operatorSignIn,
      boolean requireAction) {
    return new TurnstileInterceptor(
        cloudflare,
        new TurnstileProperties(
            true,
            TestData.secret("", 40),
            failOpen,
            3,
            Duration.ofMinutes(15),
            TestData.secret("0x", 22),
            guestCheckout,
            everySignIn,
            operatorSignIn,
            requireAction),
        new CorsProperties(List.of("https://app.example.com:8443"), Duration.ofHours(1)),
        storefronts::hosts);
  }

  private boolean passes(TurnstileClient.Verdict verdict) throws Exception {
    return passes(verdict, false);
  }

  private boolean passes(TurnstileClient.Verdict verdict, boolean requireAction) throws Exception {
    given(cloudflare.siteverify(any())).willReturn(verdict);
    try {
      return interceptor(false, false, false, false, requireAction)
          .preHandle(withToken(), new MockHttpServletResponse(), handler());
    } catch (DomainException e) {
      assertThat(e.code()).isEqualTo(SecurityErrorCode.TURNSTILE_FAILED);
      return false;
    }
  }

  private static TurnstileClient.Verdict made(String hostname, String action) {
    return new TurnstileClient.Verdict(true, List.of(), hostname, action);
  }

  private static MockHttpServletRequest withToken() {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.addHeader(RequiresTurnstile.HEADER, TestData.secret("", 40));
    return request;
  }

  private static HandlerMethod handler() throws NoSuchMethodException {
    return new HandlerMethod(new Endpoints(), Endpoints.class.getMethod("guarded"));
  }

  /** Stand-in handlers. */
  static final class Endpoints {

    /** Needs a token on every request. */
    @RequiresTurnstile(action = "sign-up")
    public void guarded() {
      // A stand-in; the interceptor never calls it.
    }

    /** Needs a token after refused sign-ins, or on every request once that is on. */
    @RequiresTurnstile(action = "sign-in", value = RequiresTurnstile.When.AFTER_FAILED_SIGN_INS)
    public void signIn() {
      // A stand-in; the interceptor never calls it.
    }

    /** Needs a token from operators, once that is on. */
    @RequiresTurnstile(action = "operator-sign-in", value = RequiresTurnstile.When.OPERATOR_SIGN_IN)
    public void operatorSignIn() {
      // A stand-in; the interceptor never calls it.
    }

    /** Needs a token from guests, once that is on. */
    @RequiresTurnstile(action = "guest-order", value = RequiresTurnstile.When.GUEST_CHECKOUT)
    public void checkout() {
      // A stand-in; the interceptor never calls it.
    }

    /** Needs no token. */
    public void open() {
      // A stand-in; the interceptor never calls it.
    }
  }
}

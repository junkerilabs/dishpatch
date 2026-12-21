package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.method.HandlerMethod;
import tools.jackson.databind.json.JsonMapper;

class TurnstileInterceptorTest {

  private final TurnstileClient cloudflare = mock(TurnstileClient.class);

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
  void unmarkedHandler_isNotChecked() throws Exception {
    HandlerMethod open = new HandlerMethod(new Endpoints(), Endpoints.class.getMethod("open"));

    assertThat(
            interceptor(false)
                .preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(), open))
        .isTrue();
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
  }

  @Test
  void siteverify_keepsTheSecretOutOfToString() {
    String secret = TestData.secret("", 40);
    TurnstileClient.Siteverify siteverify =
        new TurnstileClient.Siteverify(secret, TestData.secret("", 40), TestData.ipv4());

    assertThat(siteverify.toString()).doesNotContain(secret);
  }

  private TurnstileInterceptor interceptor(boolean failOpen) {
    return new TurnstileInterceptor(
        cloudflare,
        new TurnstileProperties(
            true,
            TestData.secret("", 40),
            failOpen,
            3,
            Duration.ofMinutes(15),
            TestData.secret("0x", 22)));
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
    @RequiresTurnstile
    public void guarded() {
      // A stand-in; the interceptor never calls it.
    }

    /** Needs no token. */
    public void open() {
      // A stand-in; the interceptor never calls it.
    }
  }
}

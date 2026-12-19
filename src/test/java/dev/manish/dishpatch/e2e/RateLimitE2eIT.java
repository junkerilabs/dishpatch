package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.api.SignInController;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;

/**
 * The sign-in rate limit over real HTTP, keyed by the caller's real address (KAN-65). The limit is
 * lowered so it can be reached, which needs its own application context.
 */
@TestPropertySource(
    properties = {
      "dishpatch.rate-limit.policies[0].name=sign-in",
      "dishpatch.rate-limit.policies[0].method=POST",
      "dishpatch.rate-limit.policies[0].path=/api/v1/auth/login",
      "dishpatch.rate-limit.policies[0].capacity=2",
      "dishpatch.rate-limit.policies[0].period=1m"
    })
class RateLimitE2eIT extends ApiE2eTest {

  @Test
  void signInOverTheLimit_isTooManyRequestsWithRetryAfter() {
    ApiSession browser = browser(newTenant());
    Map<String, String> wrong = Map.of("email", newEmail(), "password", "not the password");

    browser.post(SignInController.AUTH_PATH + "/login", wrong).expectStatus().isUnauthorized();
    browser.post(SignInController.AUTH_PATH + "/login", wrong).expectStatus().isUnauthorized();

    browser
        .post(SignInController.AUTH_PATH + "/login", wrong)
        .expectStatus()
        .isEqualTo(429)
        .expectHeader()
        .exists(HttpHeaders.RETRY_AFTER)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("RATE_LIMITED");
  }
}

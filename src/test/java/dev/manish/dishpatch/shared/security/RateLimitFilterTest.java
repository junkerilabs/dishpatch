package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

class RateLimitFilterTest {

  private static final String LOGIN = "/api/v1/auth/login";

  private final RateLimitFilter filter =
      new RateLimitFilter(
          new RateLimitProperties(
              List.of(
                  new RateLimitProperties.Policy(
                      "sign-in", HttpMethod.POST, LOGIN, 2, Duration.ofMinutes(1)))),
          new SecurityProblems(JsonMapper.builder().build()));

  @AfterEach
  void clearCaller() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void requestsOverTheLimit_get429WithRetryAfterAndProblem() throws Exception {
    assertThat(send("POST", LOGIN, "10.0.0.1").getStatus()).isEqualTo(200);
    assertThat(send("POST", LOGIN, "10.0.0.1").getStatus()).isEqualTo(200);

    MockHttpServletResponse limited = send("POST", LOGIN, "10.0.0.1");

    assertThat(limited.getStatus()).isEqualTo(429);
    assertThat(Long.parseLong(limited.getHeader("Retry-After"))).isBetween(1L, 60L);
    assertThat(limited.getContentType()).isEqualTo("application/problem+json");
    assertThat(limited.getContentAsString()).contains("\"code\":\"RATE_LIMITED\"");
  }

  @Test
  void eachClientAddress_hasItsOwnBucket() throws Exception {
    send("POST", LOGIN, "10.0.0.1");
    send("POST", LOGIN, "10.0.0.1");

    assertThat(send("POST", LOGIN, "10.0.0.2").getStatus()).isEqualTo(200);
  }

  @Test
  void otherMethodsAndPaths_areNotLimited() throws Exception {
    for (int i = 0; i < 5; i++) {
      assertThat(send("GET", LOGIN, "10.0.0.1").getStatus()).isEqualTo(200);
      assertThat(send("POST", "/api/v1/auth/refresh", "10.0.0.1").getStatus()).isEqualTo(200);
    }
  }

  @Test
  void signedInCaller_isLimitedPerUserAcrossAddresses() throws Exception {
    SecurityContextHolder.getContext()
        .setAuthentication(new TestingAuthenticationToken("user-1", null, "ROLE_CUSTOMER"));
    send("POST", LOGIN, "10.0.0.1");
    send("POST", LOGIN, "10.0.0.2");

    assertThat(send("POST", LOGIN, "10.0.0.3").getStatus()).isEqualTo(429);
  }

  private MockHttpServletResponse send(String method, String path, String address)
      throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    request.setRemoteAddr(address);
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(request, response, new MockFilterChain());
    return response;
  }
}

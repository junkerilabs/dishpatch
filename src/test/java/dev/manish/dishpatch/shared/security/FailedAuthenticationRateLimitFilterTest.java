package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.TestData;
import jakarta.servlet.FilterChain;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

class FailedAuthenticationRateLimitFilterTest {

  private final List<String> clients = Stream.generate(TestData::ipv4).distinct().limit(2).toList();
  private final AtomicInteger reachedAuthentication = new AtomicInteger();
  private final FailedAuthenticationRateLimitFilter filter =
      new FailedAuthenticationRateLimitFilter(
          new RateLimitProperties(
              List.of(),
              new RateLimitProperties.Limit(600, Duration.ofMinutes(1)),
              new RateLimitProperties.Limit(600, Duration.ofMinutes(1)),
              new RateLimitProperties.Limit(2, Duration.ofMinutes(1))),
          new SecurityProblems(JsonMapper.builder().build()));

  @Test
  void refusedCredentials_pastTheLimit_get429_beforeTheTokenIsChecked() throws Exception {
    assertThat(send(clients.get(0), 401).getStatus()).isEqualTo(401);
    assertThat(send(clients.get(0), 401).getStatus()).isEqualTo(401);

    MockHttpServletResponse limited = send(clients.get(0), 401);

    assertThat(limited.getStatus()).isEqualTo(429);
    assertThat(Long.parseLong(limited.getHeader("Retry-After"))).isBetween(1L, 60L);
    assertThat(limited.getContentAsString()).contains("\"code\":\"RATE_LIMITED\"");
    assertThat(reachedAuthentication).hasValue(2);
    // Another address is unaffected.
    assertThat(send(clients.get(1), 401).getStatus()).isEqualTo(401);
  }

  @Test
  void requestsWithTokens_stillGoThroughOnceTheAddressIsSpent() throws Exception {
    send(clients.get(0), 401);
    send(clients.get(0), 401);

    // Staff signed in behind the same address keep working; the token is checked as usual.
    MockHttpServletRequest signedIn = new MockHttpServletRequest("GET", "/api/v1/me");
    signedIn.setRemoteAddr(clients.get(0));
    signedIn.addHeader("Authorization", "Bearer %s".formatted(TestData.secret("", 40)));
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(signedIn, response, answering(200));

    assertThat(response.getStatus()).isEqualTo(200);
  }

  @Test
  void acceptedRequests_costNothing() throws Exception {
    for (int i = 0; i < 10; i++) {
      assertThat(send(clients.get(0), 200).getStatus()).isEqualTo(200);
    }
  }

  @Test
  void nonApiPaths_areNotCounted() throws Exception {
    for (int i = 0; i < 5; i++) {
      MockHttpServletRequest request = new MockHttpServletRequest("POST", "/webhooks/stripe");
      request.setRemoteAddr(clients.get(0));
      MockHttpServletResponse response = new MockHttpServletResponse();
      filter.doFilter(request, response, answering(401));
      assertThat(response.getStatus()).isEqualTo(401);
    }
  }

  private MockHttpServletResponse send(String address, int status) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/me");
    request.setRemoteAddr(address);
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(request, response, answering(status));
    return response;
  }

  private FilterChain answering(int status) {
    return (request, response) -> {
      reachedAuthentication.incrementAndGet();
      ((jakarta.servlet.http.HttpServletResponse) response).setStatus(status);
    };
  }
}

package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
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

  private final List<String> clients = Stream.generate(TestData::ipv4).distinct().limit(3).toList();
  private final String client = clients.get(0);
  private final String otherClient = clients.get(1);
  private final String thirdClient = clients.get(2);

  private final RateLimitFilter filter =
      new RateLimitFilter(
          new RateLimitProperties(
              List.of(
                  new RateLimitProperties.Policy(
                      "sign-in", HttpMethod.POST, LOGIN, 2, Duration.ofMinutes(1))),
              new RateLimitProperties.Limit(600, Duration.ofMinutes(1)),
              new RateLimitProperties.Limit(300, Duration.ofMinutes(1)),
              new RateLimitProperties.Limit(60, Duration.ofMinutes(1))),
          new SecurityProblems(JsonMapper.builder().build()));

  @AfterEach
  void clearCaller() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void requestsOverTheLimit_get429WithRetryAfterAndProblem() throws Exception {
    assertThat(send("POST", LOGIN, client).getStatus()).isEqualTo(200);
    assertThat(send("POST", LOGIN, client).getStatus()).isEqualTo(200);

    MockHttpServletResponse limited = send("POST", LOGIN, client);

    assertThat(limited.getStatus()).isEqualTo(429);
    assertThat(Long.parseLong(limited.getHeader("Retry-After"))).isBetween(1L, 60L);
    assertThat(limited.getContentType()).isEqualTo("application/problem+json");
    assertThat(limited.getContentAsString()).contains("\"code\":\"RATE_LIMITED\"");
  }

  @Test
  void eachClientAddress_hasItsOwnBucket() throws Exception {
    send("POST", LOGIN, client);
    send("POST", LOGIN, client);

    assertThat(send("POST", LOGIN, otherClient).getStatus()).isEqualTo(200);
  }

  @Test
  void oneIpv6Network_sharesOneBucket() throws Exception {
    send("POST", LOGIN, "2001:db8:1:2::1");
    send("POST", LOGIN, "2001:db8:1:2::2");

    assertThat(send("POST", LOGIN, "2001:db8:1:2:ffff::3").getStatus()).isEqualTo(429);
    assertThat(send("POST", LOGIN, "2001:db8:1:3::1").getStatus()).isEqualTo(200);
  }

  @Test
  void otherMethodsAndPaths_areNotLimited() throws Exception {
    for (int i = 0; i < 5; i++) {
      assertThat(send("GET", LOGIN, client).getStatus()).isEqualTo(200);
      assertThat(send("POST", "/api/v1/auth/refresh", client).getStatus()).isEqualTo(200);
    }
  }

  @Test
  void signedInCaller_isLimitedPerUserAcrossAddresses() throws Exception {
    SecurityContextHolder.getContext()
        .setAuthentication(new TestingAuthenticationToken("user-1", null, "ROLE_CUSTOMER"));
    send("POST", LOGIN, client);
    send("POST", LOGIN, otherClient);

    assertThat(send("POST", LOGIN, thirdClient).getStatus()).isEqualTo(429);
  }

  /** Such as a restaurant's staff on its Wi-Fi, each allowed a few. */
  @Test
  void peopleBehindOneAddress_eachHaveTheCapacity_upToTheAddresss() throws Exception {
    RateLimitFilter shared =
        new RateLimitFilter(
            new RateLimitProperties(
                List.of(
                    new RateLimitProperties.Policy(
                        "sign-in", HttpMethod.POST, LOGIN, 1, Duration.ofHours(1), 3)),
                new RateLimitProperties.Limit(600, Duration.ofMinutes(1)),
                new RateLimitProperties.Limit(300, Duration.ofMinutes(1)),
                new RateLimitProperties.Limit(60, Duration.ofMinutes(1))),
            new SecurityProblems(JsonMapper.builder().build()));

    assertThat(sendAs(shared, "user-1", client)).isEqualTo(200);
    assertThat(sendAs(shared, "user-2", client)).isEqualTo(200);
    assertThat(sendAs(shared, "user-1", client)).isEqualTo(429);
    assertThat(sendAs(shared, "user-3", client)).isEqualTo(429);
    assertThat(sendAs(shared, "user-3", otherClient)).isEqualTo(429);
    assertThat(sendAs(shared, "user-4", otherClient)).isEqualTo(200);
  }

  private int sendAs(RateLimitFilter filter, String user, String address) throws Exception {
    SecurityContextHolder.getContext()
        .setAuthentication(new TestingAuthenticationToken(user, null, "ROLE_STAFF"));
    return send(filter, "POST", LOGIN, address).getStatus();
  }

  @Test
  void aggregateLimit_coversEveryApiPath_perAddressAnonymously_perUserWhenSignedIn()
      throws Exception {
    RateLimitFilter global =
        new RateLimitFilter(
            new RateLimitProperties(
                List.of(),
                new RateLimitProperties.Limit(2, Duration.ofMinutes(1)),
                new RateLimitProperties.Limit(3, Duration.ofMinutes(1)),
                new RateLimitProperties.Limit(60, Duration.ofMinutes(1))),
            new SecurityProblems(JsonMapper.builder().build()));

    assertThat(send(global, "GET", "/api/v1/me", client).getStatus()).isEqualTo(200);
    assertThat(send(global, "GET", "/api/v1/locations", client).getStatus()).isEqualTo(200);
    assertThat(send(global, "GET", "/api/v1/me", client).getStatus()).isEqualTo(429);
    assertThat(send(global, "GET", "/api/v1/me", otherClient).getStatus()).isEqualTo(200);
    // An escaped letter is still the same path to Spring MVC, so it counts too.
    assertThat(send(global, "GET", "/%61pi/v1/me", client).getStatus()).isEqualTo(429);
    // Webhooks are not API paths and are not counted.
    assertThat(send(global, "POST", "/webhooks/stripe", client).getStatus()).isEqualTo(200);

    // Signed in, the caller counts against their own user bucket, not the spent address, so staff
    // behind one shared address do not use up each other's limit.
    SecurityContextHolder.getContext()
        .setAuthentication(new TestingAuthenticationToken("user-1", null, "ROLE_STAFF"));
    for (int i = 0; i < 3; i++) {
      assertThat(send(global, "GET", "/api/v1/me", client).getStatus()).isEqualTo(200);
    }
    assertThat(send(global, "GET", "/api/v1/me", otherClient).getStatus()).isEqualTo(429);
    SecurityContextHolder.getContext()
        .setAuthentication(new TestingAuthenticationToken("user-2", null, "ROLE_STAFF"));
    assertThat(send(global, "GET", "/api/v1/me", client).getStatus()).isEqualTo(200);
  }

  private MockHttpServletResponse send(
      RateLimitFilter filter, String method, String path, String address) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    request.setRemoteAddr(address);
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(request, response, new MockFilterChain());
    return response;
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

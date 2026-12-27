package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.shared.ratelimit.DatabaseBuckets;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * With {@code RATE_LIMIT_SHARED=true}, requests counted by one instance count on another (KAN-294).
 */
@SpringBootTest(
    properties = {
      "RATE_LIMIT_SHARED=true",
      "dishpatch.rate-limit.policies[0].name=sign-in",
      "dishpatch.rate-limit.policies[0].method=POST",
      "dishpatch.rate-limit.policies[0].path=/api/v1/auth/login",
      "dishpatch.rate-limit.policies[0].capacity=2",
      "dishpatch.rate-limit.policies[0].period=1m"
    })
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class SharedRateLimitIT {

  private static final String LOGIN = "/api/v1/auth/login";

  @Autowired private MockMvc mvc;
  @Autowired private RateLimitProperties properties;
  @Autowired private DataSource dataSource;

  private final String slug = "t-" + UUID.randomUUID();

  @Test
  void limitSpentThroughOneInstance_refusesOnAnother() throws Exception {
    JdbcClient.create(dataSource)
        .sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(UUID.randomUUID(), slug, slug)
        .update();
    String address = TestData.ipv4();
    signIn(address, 400);
    signIn(address, 400);
    signIn(address, 429);

    MockHttpServletResponse answer = onAnotherInstance(address);

    assertThat(answer.getStatus()).isEqualTo(429);
    assertThat(answer.getHeader("Retry-After")).isNotNull();
    assertThat(onAnotherInstance(TestData.ipv6()).getStatus()).isEqualTo(200);
  }

  /** An empty body, refused after it was counted. */
  private void signIn(String address, int expected) throws Exception {
    mvc.perform(
            post(LOGIN)
                .header("X-Tenant", slug)
                .remoteAddress(address)
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().is(expected));
  }

  private MockHttpServletResponse onAnotherInstance(String address) throws Exception {
    RateLimitFilter other =
        new RateLimitFilter(
            properties,
            new SecurityProblems(JsonMapper.builder().build()),
            new DatabaseBuckets(dataSource));
    MockHttpServletRequest request = new MockHttpServletRequest("POST", LOGIN);
    request.setRemoteAddr(address);
    MockHttpServletResponse response = new MockHttpServletResponse();
    other.doFilter(request, response, new MockFilterChain());
    return response;
  }
}

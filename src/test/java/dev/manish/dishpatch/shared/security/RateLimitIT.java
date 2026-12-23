package dev.manish.dishpatch.shared.security;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** The sign-in rate limit through the whole filter chain, with a limit low enough to reach. */
@SpringBootTest(
    properties = {
      "dishpatch.rate-limit.policies[0].name=sign-in",
      "dishpatch.rate-limit.policies[0].method=POST",
      "dishpatch.rate-limit.policies[0].path=/api/v1/auth/login",
      "dishpatch.rate-limit.policies[0].capacity=2",
      "dishpatch.rate-limit.policies[0].period=1m",
      "dishpatch.rate-limit.global.capacity=4",
      "dishpatch.rate-limit.global.period=1m",
      "dishpatch.rate-limit.unauthorized.capacity=10",
      "dishpatch.rate-limit.unauthorized.period=1m"
    })
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class RateLimitIT {

  @Autowired private MockMvc mvc;
  @Autowired private DataSource dataSource;

  private final String credentials =
      "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(TestData.email(), TestData.password());

  @Test
  void signInOverTheLimit_gets429ProblemWithRetryAfter() throws Exception {
    String slug = "t-" + UUID.randomUUID();
    JdbcClient.create(dataSource)
        .sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(UUID.randomUUID(), slug, slug)
        .update();

    login(slug).andExpect(status().isUnauthorized());
    login(slug).andExpect(status().isUnauthorized());

    login(slug)
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists("Retry-After"))
        .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
        .andExpect(jsonPath("$.status").value(429));
  }

  @Test
  void globalLimit_coversPathsWithoutTheirOwnPolicy() throws Exception {
    // Four anonymous requests from this address pass the global bucket; the fifth is refused
    // before it reaches the endpoint (KAN-252).
    String address = TestData.ipv4();
    for (int i = 0; i < 4; i++) {
      mvc.perform(get("/api/v1/me").remoteAddress(address)).andExpect(status().isUnauthorized());
    }
    mvc.perform(get("/api/v1/me").remoteAddress(address))
        .andExpect(status().isTooManyRequests())
        .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
  }

  @Test
  void refusedCredentials_fromOneAddress_stopItsAnonymousRequests() throws Exception {
    // A bad bearer token is refused with 401 before the policy and aggregate limits run, so
    // refused credentials have their own per-address bucket (KAN-252). Once it is spent, the
    // address's anonymous requests get 429; requests with a token are still checked as usual.
    String address = TestData.ipv4();
    String bearer = "Bearer %s".formatted(TestData.secret("", 40));
    for (int i = 0; i < 10; i++) {
      mvc.perform(
              get("/api/v1/locations")
                  .remoteAddress(address)
                  .header(HttpHeaders.AUTHORIZATION, bearer))
          .andExpect(status().isUnauthorized());
    }
    mvc.perform(get("/api/v1/me").remoteAddress(address))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists("Retry-After"))
        .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    mvc.perform(
            get("/api/v1/locations")
                .remoteAddress(address)
                .header(HttpHeaders.AUTHORIZATION, bearer))
        .andExpect(status().isUnauthorized());
  }

  private ResultActions login(String slug) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/login")
            .with(csrf())
            .header("X-Tenant", slug)
            .contentType(MediaType.APPLICATION_JSON)
            .content(credentials));
  }
}

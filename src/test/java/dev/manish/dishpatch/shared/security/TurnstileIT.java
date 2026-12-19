package dev.manish.dishpatch.shared.security;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.client.ResourceAccessException;

/** The Turnstile bot check through the whole filter chain, with Cloudflare stubbed. */
@SpringBootTest(
    properties = {
      "dishpatch.security.turnstile.enabled=true",
      "dishpatch.security.turnstile.secret-key=test-secret",
      "dishpatch.security.turnstile.failed-sign-ins-before-check=2"
    })
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class TurnstileIT {

  private static final String FORGOT = "{\"email\":\"nobody@example.com\"}";

  @Autowired private MockMvc mvc;
  @Autowired private DataSource dataSource;

  @MockitoBean private TurnstileClient cloudflare;

  private String slug;

  @BeforeEach
  void setUp() {
    slug = "t-" + UUID.randomUUID();
    JdbcClient.create(dataSource)
        .sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(UUID.randomUUID(), slug, slug)
        .update();
  }

  @Test
  void withoutToken_isRefusedBeforeTheHandler() throws Exception {
    mvc.perform(
            json(post("/api/v1/auth/register"))
                .content("{\"email\":\"a@example.com\",\"password\":\"x\",\"name\":\"A\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("TURNSTILE_REQUIRED"))
        .andExpect(matchesContract());
    verify(cloudflare, never()).siteverify(any());
  }

  @Test
  void refusedToken_getsTurnstileFailed() throws Exception {
    given(cloudflare.siteverify(any()))
        .willReturn(new TurnstileClient.Verdict(false, List.of("timeout-or-duplicate")));

    forgot("used-token")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("TURNSTILE_FAILED"))
        .andExpect(matchesContract());
  }

  @Test
  void validToken_reachesTheHandlerAndSendsSecretTokenAndAddress() throws Exception {
    given(cloudflare.siteverify(any())).willReturn(new TurnstileClient.Verdict(true, List.of()));

    forgot("good-token").andExpect(status().isAccepted()).andExpect(matchesContract());

    verify(cloudflare)
        .siteverify(new TurnstileClient.Siteverify("test-secret", "good-token", "127.0.0.1"));
  }

  @Test
  void cloudflareUnreachable_failsClosedWith503() throws Exception {
    given(cloudflare.siteverify(any())).willThrow(new ResourceAccessException("read timed out"));

    forgot("good-token")
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"))
        .andExpect(matchesContract());
  }

  @Test
  void signIn_needsTokenOnlyAfterRefusedSignInsFromThatAddress() throws Exception {
    login("10.0.0.7", null).andExpect(status().isUnauthorized());
    login("10.0.0.7", null).andExpect(status().isUnauthorized());

    login("10.0.0.7", null)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("TURNSTILE_REQUIRED"));
    // Another address is not challenged.
    login("10.0.0.8", null).andExpect(status().isUnauthorized());

    given(cloudflare.siteverify(any())).willReturn(new TurnstileClient.Verdict(true, List.of()));
    login("10.0.0.7", "good-token").andExpect(status().isUnauthorized());
    verify(cloudflare)
        .siteverify(new TurnstileClient.Siteverify("test-secret", "good-token", "10.0.0.7"));
  }

  private ResultActions forgot(String token) throws Exception {
    return mvc.perform(
        json(post("/api/v1/auth/password/forgot"))
            .header(RequiresTurnstile.HEADER, token)
            .content(FORGOT));
  }

  private ResultActions login(String address, String token) throws Exception {
    MockHttpServletRequestBuilder request =
        json(post("/api/v1/auth/login"))
            .with(r -> {
              r.setRemoteAddr(address);
              return r;
            })
            .content("{\"email\":\"nobody@example.com\",\"password\":\"not the password\"}");
    if (token != null) {
      request.header(RequiresTurnstile.HEADER, token);
    }
    return mvc.perform(request);
  }

  private MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request) {
    return request.with(csrf()).header("X-Tenant", slug).contentType(MediaType.APPLICATION_JSON);
  }
}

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
import dev.manish.dishpatch.support.TestData;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.client.ResourceAccessException;

/** The Turnstile bot check through the whole filter chain, with Cloudflare stubbed. */
@SpringBootTest(
    properties = {
      "dishpatch.security.turnstile.enabled=true",
      "dishpatch.security.turnstile.failed-sign-ins-before-check=2"
    })
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class TurnstileIT {

  private static final String SECRET = TestData.secret("", 32);

  @Autowired private MockMvc mvc;
  @Autowired private DataSource dataSource;

  @MockitoBean private TurnstileClient cloudflare;

  private final String email = TestData.email();
  private final String password = TestData.password();
  private final String goodToken = TestData.secret("", 40);
  private final List<String> clients = Stream.generate(TestData::ipv4).distinct().limit(2).toList();
  private final String client = clients.get(0);
  private final String otherClient = clients.get(1);

  private String slug;

  @DynamicPropertySource
  static void turnstileSecret(DynamicPropertyRegistry registry) {
    registry.add("dishpatch.security.turnstile.secret-key", () -> SECRET);
    registry.add("dishpatch.cors.allowed-origins", () -> "https://app.example.com");
  }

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
                .content(
                    "{\"email\":\"%s\",\"password\":\"%s\",\"name\":\"%s\"}"
                        .formatted(email, password, TestData.fullName())))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("TURNSTILE_REQUIRED"))
        .andExpect(matchesContract());
    verify(cloudflare, never()).siteverify(any());
  }

  @Test
  void refusedToken_getsTurnstileFailed() throws Exception {
    given(cloudflare.siteverify(any()))
        .willReturn(
            new TurnstileClient.Verdict(false, List.of("timeout-or-duplicate"), null, null));

    forgot(TestData.secret("", 40))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("TURNSTILE_FAILED"))
        .andExpect(matchesContract());
  }

  @Test
  void validToken_reachesTheHandlerAndSendsSecretTokenAndAddress() throws Exception {
    given(cloudflare.siteverify(any())).willReturn(solvedOn("app.example.com"));

    forgot(goodToken).andExpect(status().isAccepted()).andExpect(matchesContract());

    verify(cloudflare).siteverify(new TurnstileClient.Siteverify(SECRET, goodToken, "127.0.0.1"));
  }

  @Test
  void tokenSolvedOnAnotherSite_getsTurnstileFailed() throws Exception {
    given(cloudflare.siteverify(any())).willReturn(solvedOn("evil.example.net"));

    forgot(goodToken)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("TURNSTILE_FAILED"))
        .andExpect(matchesContract());
  }

  @Test
  void cloudflareUnreachable_failsClosedWith503() throws Exception {
    given(cloudflare.siteverify(any())).willThrow(new ResourceAccessException("read timed out"));

    forgot(goodToken)
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"))
        .andExpect(matchesContract());
  }

  @Test
  void signIn_needsTokenOnlyAfterRefusedSignInsFromThatAddress() throws Exception {
    login(client, null).andExpect(status().isUnauthorized());
    login(client, null).andExpect(status().isUnauthorized());

    login(client, null)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("TURNSTILE_REQUIRED"));
    // Another address is not challenged.
    login(otherClient, null).andExpect(status().isUnauthorized());

    given(cloudflare.siteverify(any())).willReturn(solvedOn("app.example.com"));
    login(client, goodToken).andExpect(status().isUnauthorized());
    verify(cloudflare).siteverify(new TurnstileClient.Siteverify(SECRET, goodToken, client));
  }

  private static TurnstileClient.Verdict solvedOn(String hostname) {
    return new TurnstileClient.Verdict(true, List.of(), hostname, "");
  }

  private ResultActions forgot(String token) throws Exception {
    return mvc.perform(
        json(post("/api/v1/auth/password/forgot"))
            .header(RequiresTurnstile.HEADER, token)
            .content("{\"email\":\"%s\"}".formatted(email)));
  }

  private ResultActions login(String address, String token) throws Exception {
    MockHttpServletRequestBuilder request =
        json(post("/api/v1/auth/login"))
            .with(r -> {
              r.setRemoteAddr(address);
              return r;
            })
            .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password));
    if (token != null) {
      request.header(RequiresTurnstile.HEADER, token);
    }
    return mvc.perform(request);
  }

  private MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request) {
    return request.with(csrf()).header("X-Tenant", slug).contentType(MediaType.APPLICATION_JSON);
  }
}

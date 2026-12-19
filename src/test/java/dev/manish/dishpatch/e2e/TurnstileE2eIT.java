package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import dev.manish.dishpatch.identity.api.SignInController;
import dev.manish.dishpatch.shared.security.RequiresTurnstile;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Cloudflare Turnstile bot check over real HTTP (KAN-59). The application's HTTP client calls a
 * stand-in for Cloudflare's siteverify endpoint, run on the JDK's built-in HTTP server, which
 * accepts only the token {@link #GOOD_TOKEN}. Turnstile is switched on here, so this class needs
 * its own application context.
 */
@TestPropertySource(
    properties = {
      "dishpatch.security.turnstile.enabled=true",
      "dishpatch.security.turnstile.failed-sign-ins-before-check=2"
    })
class TurnstileE2eIT extends ApiE2eTest {

  // Made up for each run, so no credential-like value is written in the code.
  private static final String SECRET = UUID.randomUUID().toString();
  private static final String GOOD_TOKEN = UUID.randomUUID().toString();
  private static final String AUTH = SignInController.AUTH_PATH;

  /** The last siteverify request the application sent. */
  private static final AtomicReference<JsonNode> LAST_SITEVERIFY = new AtomicReference<>();

  private static final HttpServer CLOUDFLARE = startCloudflare();

  @DynamicPropertySource
  static void cloudflare(DynamicPropertyRegistry registry) {
    registry.add("dishpatch.security.turnstile.secret-key", () -> SECRET);
    registry.add(
        "spring.http.serviceclient.turnstile.base-url",
        () -> "http://127.0.0.1:" + CLOUDFLARE.getAddress().getPort());
  }

  @AfterAll
  static void stopCloudflare() {
    CLOUDFLARE.stop(0);
  }

  @Test
  void register_withoutToken_isTurnstileRequired() {
    register(browser(newTenant()), null)
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("TURNSTILE_REQUIRED");
  }

  @Test
  void register_withValidToken_signsUp_andCloudflareGetsSecretTokenAndAddress() {
    register(browser(newTenant()), GOOD_TOKEN).expectStatus().isAccepted();

    JsonNode siteverify = LAST_SITEVERIFY.get();
    assertThat(siteverify.path("secret").asString()).isEqualTo(SECRET);
    assertThat(siteverify.path("response").asString()).isEqualTo(GOOD_TOKEN);
    assertThat(siteverify.path("remoteip").asString()).isEqualTo("127.0.0.1");
  }

  @Test
  void forgot_withRefusedToken_isTurnstileFailed() {
    browser(newTenant())
        .send(
            HttpMethod.POST,
            AUTH + "/password/forgot",
            Map.of("email", newEmail()),
            headers -> headers.set(RequiresTurnstile.HEADER, "used-token"))
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("TURNSTILE_FAILED");
  }

  @Test
  void login_afterRefusedSignIns_needsTheBotCheck() {
    ApiSession browser = browser(newTenant());
    login(browser, "not the password", null).expectStatus().isUnauthorized();
    login(browser, "not the password", null).expectStatus().isUnauthorized();

    login(browser, PASSWORD, null)
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("TURNSTILE_REQUIRED");
    // With a token, the sign-in is checked as usual again.
    login(browser, "not the password", GOOD_TOKEN).expectStatus().isUnauthorized();
  }

  private static ResponseSpec register(ApiSession browser, String token) {
    return browser.send(
        HttpMethod.POST,
        AUTH + "/register",
        Map.of("email", newEmail(), "password", PASSWORD, "name", "Ana"),
        headers -> {
          if (token != null) {
            headers.set(RequiresTurnstile.HEADER, token);
          }
        });
  }

  private static ResponseSpec login(ApiSession browser, String password, String token) {
    return browser.send(
        HttpMethod.POST,
        AUTH + "/login",
        Map.of("email", newEmail(), "password", password),
        headers -> {
          if (token != null) {
            headers.set(RequiresTurnstile.HEADER, token);
          }
        });
  }

  /** A stand-in for Cloudflare's siteverify endpoint that accepts only {@link #GOOD_TOKEN}. */
  private static HttpServer startCloudflare() {
    try {
      HttpServer server =
          HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
      server.createContext(
          "/turnstile/v0/siteverify",
          exchange -> {
            JsonNode request = JsonMapper.shared().readTree(exchange.getRequestBody());
            LAST_SITEVERIFY.set(request);
            boolean valid = GOOD_TOKEN.equals(request.path("response").asString());
            byte[] verdict =
                (valid
                        ? "{\"success\":true}"
                        : "{\"success\":false,\"error-codes\":[\"timeout-or-duplicate\"]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, verdict.length);
            exchange.getResponseBody().write(verdict);
            exchange.close();
          });
      server.start();
      return server;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}

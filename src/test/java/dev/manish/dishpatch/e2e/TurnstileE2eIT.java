package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.manish.dishpatch.identity.api.SignInController;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.security.RequiresTurnstile;
import dev.manish.dishpatch.support.TestData;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Cloudflare Turnstile bot check over real HTTP (KAN-59): the application calls a stand-in
 * siteverify endpoint on a local port through its real HTTP service client, timeouts included.
 *
 * <p>The stand-in answers like Cloudflare: token {@code good} passes, {@code slow} answers after
 * the read timeout, {@code down} gets a 500 as during an outage, and any other token is refused
 * with {@code invalid-input-response}.
 */
class TurnstileE2eIT extends ApiE2eTest {

  private static final String AUTH = SignInController.AUTH_PATH;

  private static final String TURNSTILE_SECRET = TestData.secret("0x", 32);

  /** Tokens Cloudflare finds valid: ours, one from another site and one from another form. */
  private static final Set<String> SOLVED = Set.of("good", "elsewhere", "other-form");

  private static final List<JsonNode> SITEVERIFY_CALLS = new CopyOnWriteArrayList<>();
  private static final HttpServer CLOUDFLARE = startCloudflare();

  @DynamicPropertySource
  static void turnstile(DynamicPropertyRegistry registry) {
    registry.add("dishpatch.security.turnstile.enabled", () -> "true");
    registry.add("dishpatch.security.turnstile.secret-key", () -> TURNSTILE_SECRET);
    registry.add("dishpatch.security.turnstile.guest-checkout", () -> "true");
    registry.add("dishpatch.cors.allowed-origins", () -> "https://example.com");
    registry.add("dishpatch.security.turnstile.failed-sign-ins-before-check", () -> "2");
    registry.add(
        "spring.http.serviceclient.turnstile.base-url",
        () -> "http://127.0.0.1:" + CLOUDFLARE.getAddress().getPort());
    registry.add("spring.http.serviceclient.turnstile.read-timeout", () -> "1s");
  }

  @AfterAll
  static void stopCloudflare() {
    CLOUDFLARE.stop(0);
  }

  @BeforeEach
  void forgetCalls() {
    SITEVERIFY_CALLS.clear();
  }

  @Test
  void forgotPassword_withoutToken_isRefused() {
    String code =
        problemCode(
            browser(newTenant())
                .post(AUTH + "/password/forgot", Map.of("email", newEmail()))
                .expectStatus()
                .isBadRequest());

    assertThat(code).isEqualTo("TURNSTILE_REQUIRED");
    assertThat(SITEVERIFY_CALLS).isEmpty();
  }

  /** An app has no cookies, so it needs no CSRF token, and the bot check still applies to it. */
  @Test
  void app_registersAndAsksForPasswordEmail_withoutCookies_butNotPastTheBotCheck() {
    Tenant tenant = newTenant();
    Map<String, Object> account =
        Map.of("email", newEmail(), "password", PASSWORD, "name", TestData.fullName());
    Map<String, Object> forgotten = Map.of("email", newEmail());

    assertThat(problemCode(app(tenant, "/register", account, null).expectStatus().isBadRequest()))
        .isEqualTo("TURNSTILE_REQUIRED");
    assertThat(
            problemCode(
                app(tenant, "/password/forgot", forgotten, null).expectStatus().isBadRequest()))
        .isEqualTo("TURNSTILE_REQUIRED");

    app(tenant, "/register", account, "good").expectStatus().is2xxSuccessful();
    app(tenant, "/password/forgot", forgotten, "good").expectStatus().isAccepted();
  }

  private ResponseSpec app(Tenant tenant, String path, Map<String, Object> body, String token) {
    return client
        .post()
        .uri(AUTH + path)
        .header("X-Tenant", tenant.getSlug())
        .headers(headers -> {
          if (token != null) {
            headers.set(RequiresTurnstile.HEADER, token);
          }
        })
        .contentType(MediaType.APPLICATION_JSON)
        .body(body)
        .exchange();
  }

  @Test
  void forgotPassword_withGoodToken_goesThroughAndSendsSecretAndToken() {
    forgot(browser(newTenant()), "good").expectStatus().isAccepted();

    assertThat(SITEVERIFY_CALLS)
        .singleElement()
        .satisfies(call -> {
          assertThat(call.path("secret").asString()).isEqualTo(TURNSTILE_SECRET);
          assertThat(call.path("response").asString()).isEqualTo("good");
          assertThat(call.path("remoteip").asString()).isEqualTo("127.0.0.1");
        });
  }

  @Test
  void forgotPassword_withRefusedToken_isRefused() {
    assertThat(problemCode(forgot(browser(newTenant()), "used").expectStatus().isBadRequest()))
        .isEqualTo("TURNSTILE_FAILED");
  }

  @Test
  void forgotPassword_withTokenFromAnotherSiteOrForm_isRefused() {
    for (String token : List.of("elsewhere", "other-form")) {
      assertThat(problemCode(forgot(browser(newTenant()), token).expectStatus().isBadRequest()))
          .as(token)
          .isEqualTo("TURNSTILE_FAILED");
    }
  }

  @Test
  void cloudflarePastTheReadTimeout_answers503() {
    assertThat(problemCode(forgot(browser(newTenant()), "slow").expectStatus().isEqualTo(503)))
        .isEqualTo("SERVICE_UNAVAILABLE");
  }

  @Test
  void cloudflareFailing_answers503_andNeverLetsTheRequestThrough() {
    assertThat(problemCode(forgot(browser(newTenant()), "down").expectStatus().isEqualTo(503)))
        .isEqualTo("SERVICE_UNAVAILABLE");
  }

  @Test
  void signIn_asksForTokenOnlyAfterRefusedSignIns() {
    Tenant tenant = newTenant();
    // Before the refusals below count, nobody needs a token, and one that is sent isn't read.
    for (Role role : List.of(Role.CUSTOMER, Role.STAFF)) {
      String email = newEmail();
      saveUser(tenant, email, role);
      browser(tenant).signIn(email, PASSWORD);
      ApiSession withToken = browser(tenant);
      withToken.useTurnstileToken("used");
      withToken.signIn(email, PASSWORD);
    }
    inside(tenant, OperatorRole.SUPPORT);
    assertThat(SITEVERIFY_CALLS).isEmpty();
    ApiSession browser = browser(tenant);
    Map<String, String> wrong = Map.of("email", newEmail(), "password", TestData.password());

    // Tries from an app (KAN-364) count with the website's, or a script would guess there instead.
    browser.post(AUTH + "/login", wrong).expectStatus().isUnauthorized();
    browser.post(AUTH + "/app/login", wrong).expectStatus().isUnauthorized();

    for (String path : List.of("/login", "/app/login")) {
      assertThat(problemCode(browser.post(AUTH + path, wrong).expectStatus().isBadRequest()))
          .as(path)
          .isEqualTo("TURNSTILE_REQUIRED");
    }
    browser
        .send(
            HttpMethod.POST,
            AUTH + "/login",
            wrong,
            headers -> headers.set(RequiresTurnstile.HEADER, "good"))
        .expectStatus()
        .isUnauthorized();
  }

  @Test
  void checkout_asksGuestsForToken_andNeverSignedInCustomers() {
    Tenant tenant = newTenant();
    String path = "/api/v1/locations/%s/orders".formatted(UUID.randomUUID());
    ApiSession guest = browser(tenant);
    String email = newEmail();
    saveUser(tenant, email, Role.CUSTOMER);
    ApiSession customer = browser(tenant);
    customer.signIn(email, PASSWORD);

    assertThat(problemCode(guest.post(path, Map.of()).expectStatus().isBadRequest()))
        .isEqualTo("TURNSTILE_REQUIRED");
    // Past the bot check, the empty order itself is what is wrong.
    assertThat(
            problemCode(
                guest
                    .send(
                        HttpMethod.POST,
                        path,
                        Map.of(),
                        headers -> headers.set(RequiresTurnstile.HEADER, "good"))
                    .expectStatus()
                    .isBadRequest()))
        .isEqualTo("VALIDATION_FAILED");
    assertThat(problemCode(customer.post(path, Map.of()).expectStatus().isBadRequest()))
        .isEqualTo("VALIDATION_FAILED");
  }

  @Test
  void bookingTable_needsToken_beforeAnythingIsLookedUp() {
    String path = "/api/v1/locations/%s/reservations".formatted(UUID.randomUUID());
    Map<String, Object> booking =
        Map.of(
            "startsAt", "2099-12-25T18:00:00Z",
            "partySize", 2,
            "name", "Ana",
            "email", newEmail(),
            "phone", "+12175550123");
    ApiSession guest = browser(newTenant());

    assertThat(problemCode(guest.post(path, booking).expectStatus().isBadRequest()))
        .isEqualTo("TURNSTILE_REQUIRED");
    guest
        .send(
            HttpMethod.POST,
            path,
            booking,
            headers -> {
              headers.set(RequiresTurnstile.HEADER, "good");
              headers.set(IdempotentRequest.HEADER, UUID.randomUUID().toString());
            })
        .expectStatus()
        .isNotFound();
  }

  @Test
  void contactMessage_needsToken_beforeAnythingIsLookedUp() {
    String path = "/api/v1/locations/%s/contact-messages".formatted(UUID.randomUUID());
    Map<String, Object> message =
        Map.of(
            "name", "Ana",
            "email", newEmail(),
            "subject", "QUESTION",
            "message", "Do you have parking?");
    ApiSession guest = browser(newTenant());

    assertThat(problemCode(guest.post(path, message).expectStatus().isBadRequest()))
        .isEqualTo("TURNSTILE_REQUIRED");
    guest
        .send(
            HttpMethod.POST,
            path,
            message,
            headers -> headers.set(RequiresTurnstile.HEADER, "good"))
        .expectStatus()
        .isNotFound();
  }

  @Test
  void cateringInquiry_needsToken_beforeAnythingIsLookedUp() {
    String path = "/api/v1/locations/%s/catering-inquiries".formatted(UUID.randomUUID());
    Map<String, Object> inquiry =
        Map.of(
            "name", "Ana",
            "email", newEmail(),
            "phone", "+12175550123",
            "time", "2099-12-25T18:00:00",
            "guests", 80,
            "handover", "PICKUP",
            "message", "Lunch for a team.");
    ApiSession guest = browser(newTenant());

    assertThat(problemCode(guest.post(path, inquiry).expectStatus().isBadRequest()))
        .isEqualTo("TURNSTILE_REQUIRED");
    guest
        .send(
            HttpMethod.POST,
            path,
            inquiry,
            headers -> headers.set(RequiresTurnstile.HEADER, "good"))
        .expectStatus()
        .isNotFound();
  }

  private static ResponseSpec forgot(ApiSession browser, String token) {
    return browser.send(
        HttpMethod.POST,
        AUTH + "/password/forgot",
        Map.of("email", newEmail()),
        headers -> headers.set(RequiresTurnstile.HEADER, token));
  }

  private static String problemCode(ResponseSpec response) {
    byte[] body = response.expectBody().returnResult().getResponseBody();
    return JsonMapper.shared().readTree(body).path("code").asString();
  }

  /** A stand-in for Cloudflare's siteverify endpoint on a free local port. */
  private static HttpServer startCloudflare() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/turnstile/v0/siteverify", TurnstileE2eIT::siteverify);
      // One thread per call, so a slow answer does not hold up the next test's call.
      server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
      server.start();
      return server;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void siteverify(HttpExchange exchange) throws IOException {
    JsonNode call = JsonMapper.shared().readTree(exchange.getRequestBody());
    SITEVERIFY_CALLS.add(call);
    String token = call.path("response").asString();
    if ("slow".equals(token)) {
      try {
        Thread.sleep(3_000);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
    if ("down".equals(token)) {
      byte[] outage = "{\"error\":\"internal\"}".getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(500, outage.length);
      exchange.getResponseBody().write(outage);
      exchange.close();
      return;
    }
    boolean solved = SOLVED.contains(token);
    // Every field Cloudflare documents, not only the ones the application reads.
    String answer =
        """
        {"success": %s, "error-codes": [%s], "challenge_ts": "2026-12-25T00:00:00.000Z",
         "hostname": "%s", "action": "%s", "cdata": "", "metadata": {"interactive": false}}
        """
            .formatted(
                solved,
                solved ? "" : "\"invalid-input-response\"",
                "elsewhere".equals(token) ? "evil.example.net" : "example.com",
                "other-form".equals(token) ? "contact-message" : "");
    byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "application/json");
    try {
      exchange.sendResponseHeaders(200, bytes.length);
      exchange.getResponseBody().write(bytes);
    } catch (IOException clientGone) {
      // The application stopped waiting after its read timeout, which is the point of "slow".
    } finally {
      exchange.close();
    }
  }
}

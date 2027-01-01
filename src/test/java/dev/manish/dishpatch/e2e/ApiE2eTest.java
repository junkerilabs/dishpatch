package dev.manish.dishpatch.e2e;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetupTest;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.support.FakeImageStore;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.http.server.LocalTestWebServer;
import org.springframework.context.ApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.authentication.password.CompromisedPasswordChecker;
import org.springframework.security.authentication.password.CompromisedPasswordDecision;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Base for API end-to-end tests: the whole application on a random port, called over real HTTP with
 * Spring's {@link RestTestClient}, against PostgreSQL in Testcontainers and an in-process SMTP
 * server that receives the emails the background tasks send.
 *
 * <p>Unlike the MockMvc tests, nothing is short-circuited: requests go through Tomcat, the servlet
 * filters, the real CSRF cookie flow and real bearer tokens, and every response is checked against
 * the OpenAPI contract (see {@link ApiSession}). Each test uses its own restaurant, so tests need
 * no cleanup. Every subclass shares this configuration, so Spring starts the application once for
 * all of them.
 */
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
      "db-scheduler.polling-interval=200ms",
      "CORS_ALLOWED_ORIGINS=" + ApiE2eTest.ALLOWED_ORIGIN,
      "PASSKEY_ORIGINS=" + ApiE2eTest.ALLOWED_ORIGIN,
      "PASSKEY_APP_ORIGINS=" + ApiE2eTest.ANDROID_APP,
      "PROGRAM_APPROVAL_PAGE=" + ApiE2eTest.APPROVAL_PAGE,
      "PUSH_PROVIDER=expo"
    })
@Import({
  PostgresContainerConfiguration.class,
  ApiE2eTest.Settings.class,
  FakeImageStore.Config.class,
  StripeStub.class
})
abstract class ApiE2eTest {

  /** The password of every account the tests save or sign up. */
  static final String PASSWORD = TestData.password();

  /** Another password that no account has, for refused sign-ins. */
  static final String WRONG_PASSWORD = TestData.password();

  /** The token in an emailed link. */
  static final Pattern TOKEN_PARAM = Pattern.compile("\\?token=([A-Za-z0-9_-]+)");

  /** The one browser origin allowed to call the API cross-origin. */
  static final String ALLOWED_ORIGIN = "https://shop.e2e.test";

  /** How Android names the one app that may use the website's passkeys. */
  static final String ANDROID_APP =
      "android:apk-key-hash:our-app-our-app-our-app-our-app-our-app-our";

  /** The page where a person approves an outside program. */
  static final String APPROVAL_PAGE = "https://app.e2e.test/connect";

  @Autowired RestTestClient client;
  @Autowired GreenMail smtp;
  @Autowired private TenantRepository tenants;
  @Autowired private UserRepository users;
  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private TransactionTemplate transactions;

  // The Have I Been Pwned service is not called from tests; it is a boundary we do not own.
  @MockitoBean CompromisedPasswordChecker compromisedPasswords;

  // Spring reads the addresses of HTTP service clients before a DynamicPropertyRegistrar bean runs.
  @DynamicPropertySource
  static void httpServices(DynamicPropertyRegistry registry) {
    registry.add("spring.http.serviceclient.doordash.base-url", DoorDashStub.SERVER::baseUrl);
    registry.add("spring.http.serviceclient.expo-push.base-url", ExpoPushStub.SERVER::baseUrl);
  }

  @BeforeEach
  void passwordsAreNotCompromised() {
    given(compromisedPasswords.check(anyString()))
        .willReturn(new CompromisedPasswordDecision(false));
  }

  /** Saves a new active restaurant; there is no API for creating one yet. */
  Tenant newTenant() {
    String slug = "e2e-" + UUID.randomUUID();
    return tenants.save(new Tenant(slug, "Restaurant " + slug));
  }

  /** A new browser session for the given restaurant. */
  ApiSession browser(Tenant tenant) {
    return new ApiSession(client, tenant.getSlug());
  }

  /** The emails the application sent. */
  Mailbox mailbox() {
    return new Mailbox(smtp);
  }

  /** An email address no other test uses. */
  static String newEmail() {
    return TestData.email();
  }

  /**
   * Saves an account with {@link #PASSWORD} for a role the API cannot create yet, such as owner or
   * staff, or a customer who signed up long ago. Its email is confirmed, as an account in use is.
   */
  User saveUser(Tenant tenant, String email, Role role) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              User user = new User(email, passwordEncoder.encode(PASSWORD), "Ana", role);
              user.markEmailVerified(Instant.now());
              return users.save(user);
            }));
  }

  /**
   * Saves a platform operator and takes them into a restaurant (KAN-349), with an authenticator
   * code entered just now.
   *
   * @param tenant the restaurant
   * @param role the operator's role
   * @return their session, which sends the token for that restaurant
   */
  ApiSession inside(Tenant tenant, OperatorRole role) {
    String email = newEmail();
    operators.saveAndFlush(
        new Operator(email, passwordEncoder.encode(PASSWORD), TestData.fullName(), role));
    ApiSession operator = browser(tenant);
    operator.signInAsOperator(email, PASSWORD);
    operator
        .post(
            "/api/v1/platform/tenants/%s/operator-access".formatted(tenant.getId()),
            Map.of("reason", "The owner asked for help"))
        .expectStatus()
        .isOk();
    return operator;
  }

  /**
   * Confirms a new account's email address with the link from its verification email, as the web
   * app does when the person opens it (KAN-241). The browser then signs in again, or refreshes, to
   * get an access token that carries the confirmed address.
   *
   * @param browser the session that sends the token
   * @param email the address that signed up
   */
  void confirmEmail(ApiSession browser, String email) {
    String link = Mailbox.text(mailbox().await("Confirm your email address", email));
    browser
        .post("/api/v1/auth/email/verify", Map.of("token", Mailbox.find(TOKEN_PARAM, link)))
        .expectStatus()
        .isNoContent();
  }

  /** Starts one SMTP server with the application and points the mail settings at it. */
  @TestConfiguration(proxyBeanMethods = false)
  static class Settings {

    /**
     * The tests' HTTP client, on the JDK client. A browser keeps no cookie jar the tests do not
     * control; Spring would otherwise pick whichever client a library brings, and one that stores
     * cookies itself would leak one session's CSRF cookie into another.
     */
    @Bean
    RestTestClient restTestClient(ApplicationContext context) {
      return RestTestClient.bindToServer(new JdkClientHttpRequestFactory())
          .uriBuilderFactory(LocalTestWebServer.obtain(context).uriBuilderFactory())
          .build();
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    GreenMail greenMail() {
      return new GreenMail(ServerSetupTest.SMTP.dynamicPort())
          .withConfiguration(GreenMailConfiguration.aConfig().withDisabledAuthentication());
    }

    @Bean
    DynamicPropertyRegistrar smtpProperties(GreenMail greenMail) {
      return registry -> {
        registry.add("spring.mail.host", () -> "127.0.0.1");
        registry.add("spring.mail.port", () -> greenMail.getSmtp().getPort());
      };
    }

    /**
     * Keeps the server for chat assistants open while another test's application runs. Spring
     * pauses a cached one meanwhile and starts it again later, but Spring AI 2.1.1 closes this
     * server for good at a pause, so every later call to it would get 503. An application outside
     * the tests is never paused.
     */
    @Bean
    static BeanPostProcessor assistantsServerStaysOpen() {
      return new BeanPostProcessor() {
        @Override
        public Object postProcessAfterInitialization(Object bean, String name) {
          return "webMvcModernServerTransportLifecycle".equals(name)
              ? new NeverPaused((SmartLifecycle) bean)
              : bean;
        }
      };
    }
  }

  /** Stops with the application and not when it is only paused. */
  private record NeverPaused(SmartLifecycle server) implements SmartLifecycle {

    @Override
    public void start() {
      server.start();
    }

    @Override
    public void stop() {
      server.stop();
    }

    @Override
    public boolean isRunning() {
      return server.isRunning();
    }

    @Override
    public int getPhase() {
      return server.getPhase();
    }

    @Override
    public boolean isPauseable() {
      return false;
    }
  }
}

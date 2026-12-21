package dev.manish.dishpatch.e2e;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetupTest;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.support.FakeImageStore;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.net.http.HttpClient;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.authentication.password.CompromisedPasswordChecker;
import org.springframework.security.authentication.password.CompromisedPasswordDecision;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistrar;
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
    properties = "db-scheduler.polling-interval=200ms")
@Import({
  PostgresContainerConfiguration.class,
  ApiE2eTest.Settings.class,
  FakeImageStore.Config.class
})
abstract class ApiE2eTest {

  /** The password of every account the tests save or sign up. */
  static final String PASSWORD = TestData.password();

  /** Another password that no account has, for refused sign-ins. */
  static final String WRONG_PASSWORD = TestData.password();

  /** The one browser origin allowed to call the API cross-origin. */
  static final String ALLOWED_ORIGIN = "https://shop.e2e.test";

  // Built here with the JDK client, as a browser keeps no cookie jar the tests do not control.
  // Spring would otherwise pick Apache HttpClient, which Cloudinary's SDK brings, and that client
  // stores cookies itself, so one session's CSRF cookie would leak into another.
  RestTestClient client;

  private HttpClient http;
  @LocalServerPort private int port;
  @Autowired GreenMail smtp;
  @Autowired private TenantRepository tenants;
  @Autowired private UserRepository users;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private TransactionTemplate transactions;

  // The Have I Been Pwned service is not called from tests; it is a boundary we do not own.
  @MockitoBean CompromisedPasswordChecker compromisedPasswords;

  @BeforeEach
  void connect() {
    http = HttpClient.newHttpClient();
    client =
        RestTestClient.bindToServer(new JdkClientHttpRequestFactory(http))
            .baseUrl("http://localhost:%d".formatted(port))
            .build();
  }

  @AfterEach
  void disconnect() {
    http.close();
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
   * staff. Customers sign up through the API instead.
   */
  User saveUser(Tenant tenant, String email, Role role) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status ->
                users.save(new User(email, passwordEncoder.encode(PASSWORD), "Ana", role))));
  }

  /**
   * Starts one SMTP server with the application and points the mail settings at it, and allows
   * {@link #ALLOWED_ORIGIN} as a browser origin.
   */
  @TestConfiguration(proxyBeanMethods = false)
  static class Settings {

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

    @Bean
    DynamicPropertyRegistrar corsProperties() {
      return registry -> registry.add("CORS_ALLOWED_ORIGINS", () -> ALLOWED_ORIGIN);
    }
  }
}

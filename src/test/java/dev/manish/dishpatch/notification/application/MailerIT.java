package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import com.github.kagkarlsson.scheduler.task.TaskInstanceId;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;
import dev.manish.dishpatch.notification.NotificationErrorCode;
import dev.manish.dishpatch.notification.domain.TlsMode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.MailException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Sends real messages to two in-process SMTP servers: one stands in for the platform's system
 * account, the other for a restaurant's own account, which needs a sign-in.
 */
@SpringBootTest(
    properties = {
      "dishpatch.mail.allow-unsafe-tenant-servers=true",
      "db-scheduler.polling-interval=200ms"
    })
@Import({PostgresContainerConfiguration.class, MailerIT.TestTasks.class})
class MailerIT {

  private static final Duration READ_TIMEOUT = Duration.ofSeconds(1);

  private static final String TENANT_USER = "pasta-smtp";

  /** Made up for each run, so no password is written in the source. */
  private static final String TENANT_PASSWORD = TestData.password();

  private static final String TENANT_ADDRESS = TestData.email();
  private static final String CUSTOMER = TestData.email();

  private static final TaskDescriptor<WelcomeMail> WELCOME =
      TaskDescriptor.of("test-welcome-mail", WelcomeMail.class);

  @RegisterExtension
  static final GreenMailExtension SYSTEM_SMTP =
      new GreenMailExtension(ServerSetupTest.SMTP.dynamicPort())
          .withConfiguration(GreenMailConfiguration.aConfig().withDisabledAuthentication())
          .withPerMethodLifecycle(false);

  @RegisterExtension
  static final GreenMailExtension TENANT_SMTP =
      new GreenMailExtension(ServerSetupTest.SMTP.dynamicPort())
          .withConfiguration(
              GreenMailConfiguration.aConfig()
                  .withUser(TENANT_ADDRESS, TENANT_USER, TENANT_PASSWORD))
          .withPerMethodLifecycle(false);

  @Autowired private Mailer mailer;
  @Autowired private TenantMailSettingsService settingsService;
  @Autowired private SchedulerClient schedulerClient;
  @Autowired private JdbcClient jdbc;

  @DynamicPropertySource
  static void systemSmtp(DynamicPropertyRegistry registry) {
    registry.add("spring.mail.host", () -> "127.0.0.1");
    registry.add("spring.mail.port", () -> SYSTEM_SMTP.getSmtp().getPort());
    // A short read timeout, which a restaurant's own server must get too, so a server that never
    // answers is given up on quickly.
    registry.add("spring.mail.properties[mail.smtp.timeout]", () -> READ_TIMEOUT.toMillis());
  }

  @BeforeEach
  void emptyMailboxes() throws Exception {
    SYSTEM_SMTP.purgeEmailFromAllMailboxes();
    TENANT_SMTP.purgeEmailFromAllMailboxes();
  }

  @Test
  void send_withoutTenant_goesThroughSystemAccountWithEscapedHtmlAndTextParts() throws Exception {
    mailer.send(toTeam(CUSTOMER, "<b>Ann</b>"));

    MimeMessage received = onlyMessage(SYSTEM_SMTP);
    assertThat(TENANT_SMTP.getReceivedMessages()).isEmpty();
    InternetAddress sender = (InternetAddress) received.getFrom()[0];
    assertThat(sender.getAddress()).isEqualTo("no-reply@dishpatch.localhost");
    assertThat(sender.getPersonal()).isEqualTo("Heyord");
    assertThat(received.getSubject()).isEqualTo("Hello");
    String html = part(received, "text/html");
    assertThat(html).contains("Hello &lt;b&gt;Ann&lt;/b&gt;").contains("Sent by Heyord");
    assertThat(html).doesNotContain("<b>Ann</b>");
    assertThat(part(received, "text/plain")).contains("Hello <b>Ann</b>").contains("Heyord");
  }

  // The scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  @Test
  void send_toGuestOfTenantWithoutOwnAccount_usesSystemAccountWithTheRestaurantsName()
      throws Exception {
    try (TenantContext.Scope scope = TenantContext.open(newTenant())) {
      mailer.send(greeting(CUSTOMER, "Ann"));
    }

    MimeMessage received = onlyMessage(SYSTEM_SMTP);
    assertThat((InternetAddress) received.getFrom()[0])
        .isEqualTo(new InternetAddress("no-reply@dishpatch.localhost", "Pasta Place"));
    assertThat(((InternetAddress) received.getFrom()[0]).getPersonal()).isEqualTo("Pasta Place");
    assertThat(part(received, "text/html")).contains("Sent by Pasta Place");
    assertThat(TENANT_SMTP.getReceivedMessages()).isEmpty();
  }

  @SuppressWarnings("try")
  @Test
  void send_toGuest_looksLikeTheRestaurantsWebsite_andToItsTeamLikeThePlatform() throws Exception {
    UUID tenantId = newTenant();
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      mailer.send(greeting(CUSTOMER, "Ann"));
      // Nobody picked a look yet, so the website has the default theme.
      assertThat(part(onlyMessage(SYSTEM_SMTP), "text/html")).contains("Yatra One", "#FFF8EC");

      pickTheme(tenantId, "TABLE");
      SYSTEM_SMTP.purgeEmailFromAllMailboxes();
      mailer.send(greeting(CUSTOMER, "Ann"));
      assertThat(part(onlyMessage(SYSTEM_SMTP), "text/html"))
          .contains("Newsreader", "#1B1114", "https://pictures.example/pasta.png")
          .contains("/theme-fonts/table.css")
          .doesNotContain("platform-icon");

      SYSTEM_SMTP.purgeEmailFromAllMailboxes();
      mailer.send(toTeam(CUSTOMER, "Ann"));
      MimeMessage toTeam = onlyMessage(SYSTEM_SMTP);
      assertThat(part(toTeam, "text/html"))
          .contains("cid:platform-icon", "#F6F2E9")
          .doesNotContain("Newsreader", "pasta.png");
      assertThat(hasPart(toTeam, "image/png")).isTrue();
    }
  }

  @SuppressWarnings("try")
  @Test
  void send_toTeamOfTenantWithOwnAccount_comesFromThePlatform() throws Exception {
    try (TenantContext.Scope scope = TenantContext.open(newTenant())) {
      save(settings(TENANT_SMTP.getSmtp().getPort(), TENANT_PASSWORD));
      mailer.send(toTeam(TestData.email(), "Ann"));
    }

    InternetAddress sender = (InternetAddress) onlyMessage(SYSTEM_SMTP).getFrom()[0];
    assertThat(sender.getAddress()).isEqualTo("no-reply@dishpatch.localhost");
    assertThat(sender.getPersonal()).isEqualTo("Heyord");
    assertThat(TENANT_SMTP.getReceivedMessages()).isEmpty();
  }

  @SuppressWarnings("try")
  @Test
  void save_anotherVersion_isRefused() {
    try (TenantContext.Scope scope = TenantContext.open(newTenant())) {
      SaveMailSettings command = settings(2525, TENANT_PASSWORD);
      IfMatch none = IfMatch.require("\"0\"");

      assertThat(settingsService.save(none, command).version()).isEqualTo(1);
      assertThatThrownBy(() -> settingsService.save(none, command))
          .isInstanceOfSatisfying(
              DomainException.class,
              error -> assertThat(error.code()).isEqualTo(PlatformErrorCode.PRECONDITION_FAILED));
      assertThat(settingsService.save(IfMatch.require("\"1\""), settings(2526, TENANT_PASSWORD)))
          .extracting(MailSettingsView::version, MailSettingsView::port)
          .containsExactly(2L, 2526);
    }
  }

  @SuppressWarnings("try")
  @Test
  void send_tenantWithOwnAccount_signsInThereAndSendsAsTheRestaurant() throws Exception {
    try (TenantContext.Scope scope = TenantContext.open(newTenant())) {
      save(settings(TENANT_SMTP.getSmtp().getPort(), TENANT_PASSWORD));
      mailer.send(greeting(CUSTOMER, "Ann"));
    }

    MimeMessage received = onlyMessage(TENANT_SMTP);
    assertThat(SYSTEM_SMTP.getReceivedMessages()).isEmpty();
    assertThat((InternetAddress) received.getFrom()[0])
        .isEqualTo(new InternetAddress(TENANT_ADDRESS, "Pasta Place"));
    assertThat(part(received, "text/html")).contains("Pasta Place");
  }

  @SuppressWarnings("try")
  @Test
  void send_tenantWithWrongPassword_failsInsteadOfFallingBack() {
    try (TenantContext.Scope scope = TenantContext.open(newTenant())) {
      save(settings(TENANT_SMTP.getSmtp().getPort(), TestData.password()));
      MailMessage message = greeting(CUSTOMER, "Ann");

      assertThatThrownBy(() -> mailer.send(message)).isInstanceOf(MailException.class);
    }

    assertThat(SYSTEM_SMTP.getReceivedMessages()).isEmpty();
    assertThat(TENANT_SMTP.getReceivedMessages()).isEmpty();
  }

  @SuppressWarnings("try")
  @Test
  void send_tenantServerThatNeverAnswers_givesUpAtTheReadTimeout_withoutFallingBack()
      throws Exception {
    try (ServerSocket silent = new ServerSocket(0);
        TenantContext.Scope scope = TenantContext.open(newTenant())) {
      // Accepts the connection and never sends SMTP's greeting.
      Thread listener =
          Thread.ofVirtual()
              .start(() -> {
                try (var connection = silent.accept()) {
                  Thread.sleep(READ_TIMEOUT.multipliedBy(10));
                } catch (IOException | InterruptedException ignored) {
                  // The test is over.
                }
              });
      try {
        save(settings(silent.getLocalPort(), TENANT_PASSWORD));
        MailMessage message = greeting(CUSTOMER, "Ann");
        long started = System.nanoTime();

        assertThatThrownBy(() -> mailer.send(message)).isInstanceOf(MailException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - started))
            .isBetween(READ_TIMEOUT.minusMillis(200), READ_TIMEOUT.multipliedBy(5));
      } finally {
        listener.interrupt();
        listener.join(READ_TIMEOUT);
      }
    }

    assertThat(SYSTEM_SMTP.getReceivedMessages()).isEmpty();
  }

  @SuppressWarnings("try")
  @Test
  void save_storesPasswordEncryptedAndNeverShowsItBack() {
    UUID tenantId = newTenant();
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      MailSettingsView saved = save(settings(2525, TENANT_PASSWORD));
      assertThat(saved.passwordSet()).isTrue();
      assertThat(saved.toString()).doesNotContain(TENANT_PASSWORD);

      // An empty password keeps the stored one for the same server.
      save(settings(2525, ""));
      assertThat(settingsService.currentAccount().orElseThrow().password())
          .isEqualTo(TENANT_PASSWORD);
      // A different port is a different server: the stored password is not sent there (KAN-265).
      assertThatThrownBy(() -> save(settings(2526, "")))
          .isInstanceOfSatisfying(
              DomainException.class,
              error ->
                  assertThat(error.code()).isEqualTo(NotificationErrorCode.MAIL_PASSWORD_REQUIRED));
      assertThat(settingsService.find().orElseThrow().port()).isEqualTo(2525);
    }

    String stored =
        jdbc.sql("SELECT password_encrypted FROM tenant_mail_settings WHERE tenant_id = :id")
            .param("id", tenantId)
            .query(String.class)
            .single();
    assertThat(stored).doesNotContain(TENANT_PASSWORD).matches("[A-Za-z0-9+/]+=*");
  }

  @SuppressWarnings("try")
  @Test
  void save_userNameWithoutAnyPassword_isRefused() {
    try (TenantContext.Scope scope = TenantContext.open(newTenant())) {
      SaveMailSettings command = settings(2525, "");

      assertThatThrownBy(() -> save(command))
          .isInstanceOfSatisfying(
              DomainException.class,
              error ->
                  assertThat(error.code()).isEqualTo(NotificationErrorCode.MAIL_PASSWORD_REQUIRED));
    }
  }

  @SuppressWarnings("try")
  @Test
  void remove_sendsThroughSystemAccountAgain() throws Exception {
    try (TenantContext.Scope scope = TenantContext.open(newTenant())) {
      save(settings(TENANT_SMTP.getSmtp().getPort(), TENANT_PASSWORD));
      settingsService.remove();
      assertThat(settingsService.find()).isEmpty();
      mailer.send(greeting(CUSTOMER, "Ann"));
    }

    onlyMessage(SYSTEM_SMTP);
    assertThat(TENANT_SMTP.getReceivedMessages()).isEmpty();
  }

  @SuppressWarnings("try")
  @Test
  void task_failsWhileServerIsDown_thenSendsWhenRetried() throws Exception {
    UUID tenantId = newTenant();
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      save(settings(closedPort(), TENANT_PASSWORD));
      schedulerClient.scheduleIfNotExists(
          WELCOME
              .instance("welcome-1")
              .data(new WelcomeMail(TenantTaskData.currentTenantId()))
              .scheduledTo(Instant.now()));
    }

    await().atMost(Duration.ofSeconds(20)).until(() -> consecutiveFailures("welcome-1") == 1);
    assertThat(TENANT_SMTP.getReceivedMessages()).isEmpty();

    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      // The working server is on another port, so the password is entered again (KAN-265).
      save(settings(TENANT_SMTP.getSmtp().getPort(), TENANT_PASSWORD));
    }
    schedulerClient.reschedule(
        TaskInstanceId.of(WELCOME.getTaskName(), "welcome-1"), Instant.now());

    assertThat(TENANT_SMTP.waitForIncomingEmail(20_000, 1)).isTrue();
    assertThat(SYSTEM_SMTP.getReceivedMessages()).isEmpty();
  }

  /** Saves whatever is stored now. */
  private MailSettingsView save(SaveMailSettings command) {
    return settingsService.save(IfMatch.require("*"), command);
  }

  private UUID newTenant() {
    UUID id = UUID.randomUUID();
    jdbc.sql("INSERT INTO tenants (id, slug, name) VALUES (:id, :slug, 'Pasta Place')")
        .param("id", id)
        .param("slug", "pasta-" + id.toString().substring(0, 8))
        .update();
    return id;
  }

  /** What an operator picks in the console, and the restaurant's own logo. */
  private void pickTheme(UUID tenantId, String theme) {
    jdbc.sql(
            """
            INSERT INTO site_designs (id, tenant_id, theme, header, top, footer, draft, published,
                changed_at, changed_by, changed_by_operator)
            VALUES (:id, :id, :theme, 'CLASSIC', 'STILL_PHOTO', 'SIMPLE',
                '{"top": {"imageUrls": []}, "sections": []}',
                '{"top": {"imageUrls": []}, "sections": []}', now(), :id, true)
            """)
        .param("id", tenantId)
        .param("theme", theme)
        .update();
    jdbc.sql("UPDATE tenants SET logo_url = 'https://pictures.example/pasta.png' WHERE id = :id")
        .param("id", tenantId)
        .update();
  }

  private int consecutiveFailures(String id) {
    return jdbc.sql(
            "SELECT consecutive_failures FROM scheduled_tasks"
                + " WHERE task_name = 'test-welcome-mail' AND task_instance = :id")
        .param("id", id)
        .query(Integer.class)
        .optional()
        .orElse(0);
  }

  private static SaveMailSettings settings(int port, String password) {
    return new SaveMailSettings(
        "127.0.0.1", port, TlsMode.NONE, TENANT_USER, password, TENANT_ADDRESS, "Pasta Place");
  }

  static MailMessage greeting(String to, String name) {
    Map<String, Object> variables = new HashMap<>();
    variables.put("name", name);
    return MailMessage.toGuest(to, "Hello", "test-greeting", variables, null);
  }

  private static MailMessage toTeam(String to, String name) {
    return MailMessage.toTeam(to, "Hello", "test-greeting", Map.of("name", name));
  }

  private static MimeMessage onlyMessage(GreenMailExtension server) {
    assertThat(server.waitForIncomingEmail(10_000, 1)).isTrue();
    assertThat(server.getReceivedMessages()).hasSize(1);
    return server.getReceivedMessages()[0];
  }

  /** The decoded content of the first part with this content type, searched depth first. */
  private static String part(Part part, String contentType) throws Exception {
    if (part.isMimeType(contentType)) {
      return (String) part.getContent();
    }
    if (part.getContent() instanceof Multipart multipart) {
      for (int i = 0; i < multipart.getCount(); i++) {
        BodyPart child = multipart.getBodyPart(i);
        String found = part(child, contentType);
        if (!found.isEmpty()) {
          return found;
        }
      }
    }
    return "";
  }

  /** Whether a message has a part of a content type, such as a picture in it. */
  private static boolean hasPart(Part part, String contentType) throws Exception {
    if (part.getContent() instanceof Multipart multipart) {
      for (int i = 0; i < multipart.getCount(); i++) {
        if (hasPart(multipart.getBodyPart(i), contentType)) {
          return true;
        }
      }
      return false;
    }
    return part.isMimeType(contentType);
  }

  /** A local port with nothing listening, so connecting to it fails at once. */
  private static int closedPort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }

  record WelcomeMail(UUID tenantId) implements TenantTaskData {}

  @TestConfiguration(proxyBeanMethods = false)
  static class TestTasks {

    @Bean
    OneTimeTask<WelcomeMail> welcomeMailTask(Mailer mailer) {
      return Tasks.oneTime(WELCOME)
          .onFailure(SideEffectRetries.retryThenKeep())
          .execute((instance, context) -> mailer.send(greeting(TestData.email(), "friend")));
    }
  }
}

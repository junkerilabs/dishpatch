package dev.manish.dishpatch.identity.api;

import static dev.manish.dishpatch.support.Mailbox.html;
import static dev.manish.dishpatch.support.Mailbox.text;
import static org.assertj.core.api.Assertions.assertThat;

import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetupTest;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.OperatorSignInFlow;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import jakarta.mail.internet.MimeMessage;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * An operator setting up an authenticator through the real API raises a security alert: a marked
 * {@code WARN} line and an email, sent by the real side-effect task, to the active admins and the
 * operator it happened to (KAN-243).
 */
@SpringBootTest(properties = "db-scheduler.polling-interval=200ms")
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class OperatorSecurityAlertIT {

  private static final String SUBJECT = "Platform operator security alert";

  @RegisterExtension
  static final GreenMailExtension SMTP =
      new GreenMailExtension(ServerSetupTest.SMTP.dynamicPort())
          .withConfiguration(GreenMailConfiguration.aConfig().withDisabledAuthentication())
          .withPerMethodLifecycle(false);

  @Autowired private MockMvc mvc;
  @Autowired private JsonMapper json;
  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private SchemaOwner schemaOwner;

  private final String password = TestData.password();
  private final Mailbox mailbox = new Mailbox(SMTP);
  private Operator enrolling;
  private Operator watching;

  @DynamicPropertySource
  static void smtp(DynamicPropertyRegistry registry) {
    registry.add("spring.mail.host", () -> "127.0.0.1");
    registry.add("spring.mail.port", () -> SMTP.getSmtp().getPort());
  }

  @BeforeEach
  void createOperators() throws Exception {
    SMTP.purgeEmailFromAllMailboxes();
    enrolling = operator(OperatorRole.SUPPORT);
    watching = operator(OperatorRole.ADMIN);
  }

  @AfterEach
  void removeOperators() {
    // The runtime login may not delete operators (V545), so the schema owner cleans up.
    schemaOwner
        .jdbc()
        .sql("delete from platform_operators where id in (:ids)")
        .param("ids", List.of(enrolling.getId(), watching.getId()))
        .update();
  }

  @Test
  void enrolment_logsTheAlertAndEmailsTheAdminsAndTheOperator(CapturedOutput output)
      throws Exception {
    new OperatorSignInFlow(mvc, json).signInFirstTime(enrolling.getEmail(), password);

    MimeMessage alert = mailbox.await(SUBJECT, watching.getEmail());
    assertThat(text(alert))
        .contains(enrolling.getName())
        .contains(enrolling.getEmail())
        .contains("set up an authenticator app")
        .contains("UTC")
        .contains("reset that operator's authenticator and check the platform audit log");
    assertThat(html(alert)).contains("set up an authenticator app");
    assertThat(text(mailbox.await(SUBJECT, enrolling.getEmail())))
        .contains("set up an authenticator app");
    assertThat(output)
        .contains(
            "OPERATOR_SECURITY_ALERT action=OPERATOR_TOTP_ENROLLED operator=%s actor=%s"
                .formatted(enrolling.getId(), enrolling.getId()));
  }

  private Operator operator(OperatorRole role) {
    return operators.saveAndFlush(
        new Operator(
            TestData.email(), passwordEncoder.encode(password), TestData.fullName(), role));
  }
}

package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import jakarta.servlet.http.Cookie;
import java.util.Locale;
import javax.sql.DataSource;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * The break-glass authenticator reset against Postgres and the real API (KAN-243). The profile is
 * on so the command's beans exist; the command itself is replaced, since it would stop the test
 * context. The web server stays on so the operator can sign in afterwards.
 */
@SpringBootTest(properties = "db-scheduler.polling-interval=200ms")
@AutoConfigureMockMvc
@ActiveProfiles(OperatorAuthenticatorResetConfiguration.PROFILE)
@TestPropertySource(
    properties = {
      "spring.main.web-application-type=servlet",
      "dishpatch.operator-reset.email=unused@example.com"
    })
@Import(PostgresContainerConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class OperatorAuthenticatorResetIT {

  @RegisterExtension
  static final GreenMailExtension SMTP =
      new GreenMailExtension(ServerSetupTest.SMTP.dynamicPort())
          .withConfiguration(GreenMailConfiguration.aConfig().withDisabledAuthentication())
          .withPerMethodLifecycle(false);

  @Autowired private OperatorAuthenticatorReset reset;
  @Autowired private OperatorAuthenticators authenticators;
  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private MockMvc mvc;
  @Autowired private JsonMapper json;
  @Autowired private DataSource dataSource;
  @Autowired private SchemaOwner schemaOwner;

  // The real command would stop the application once it ran.
  @MockitoBean private OperatorAuthenticatorResetCommand command;

  private final String password = TestData.password();
  private final Mailbox mailbox = new Mailbox(SMTP);
  private JdbcClient jdbc;
  private OperatorSignInFlow flow;
  private Operator operator;

  @DynamicPropertySource
  static void smtp(DynamicPropertyRegistry registry) {
    registry.add("spring.mail.host", () -> "127.0.0.1");
    registry.add("spring.mail.port", () -> SMTP.getSmtp().getPort());
  }

  @BeforeEach
  void createEnrolledOperator() throws Exception {
    SMTP.purgeEmailFromAllMailboxes();
    jdbc = JdbcClient.create(dataSource);
    flow = new OperatorSignInFlow(mvc, json);
    operator =
        operators.saveAndFlush(
            new Operator(
                TestData.email(),
                passwordEncoder.encode(password),
                TestData.fullName(),
                OperatorRole.SUPPORT));
  }

  @AfterEach
  void removeOperator() {
    // The runtime login may not delete operators (V545), so the schema owner cleans up.
    schemaOwner
        .jdbc()
        .sql("delete from platform_operators where id = ?")
        .param(operator.getId())
        .update();
  }

  @Test
  void reset_reopensSetUpEndsSessionsClearsTheLockAndAlerts(CapturedOutput output)
      throws Exception {
    final Cookie session = flow.signInFirstTime(operator.getEmail(), password);
    String wrongPassword = TestData.password();
    for (int i = 0; i < 3; i++) {
      flow.login(operator.getEmail(), wrongPassword).andExpect(status().isUnauthorized());
    }
    flow.login(operator.getEmail(), password).andExpect(status().isUnauthorized());

    OperatorAuthenticatorReset.Result result =
        reset.reset(operator.getEmail().toUpperCase(Locale.ROOT));

    assertThat(result.hadAuthenticator()).isTrue();
    assertThat(result.wasLocked()).isTrue();
    assertThat(authenticators.isEnrolled(operator.getId())).isFalse();
    flow.refresh(session).andExpect(status().isUnauthorized());
    flow.login(operator.getEmail(), password)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.nextStep").value("SET_UP_AUTHENTICATOR"));
    assertThat(
            jdbc.sql(
                    """
                    select count(*) from platform_audit_events
                    where action = ? and target_id = ? and actor_id is null
                    """)
                .params(OperatorAuthenticatorReset.ACTION, operator.getId().toString())
                .query(Integer.class)
                .single())
        .isEqualTo(1);
    assertThat(output)
        .contains(
            "OPERATOR_SECURITY_ALERT action=OPERATOR_TOTP_RESET_BREAK_GLASS operator=%s actor=-"
                .formatted(operator.getId()));
    // The lockout above sends its own alert with the same subject, so wait for this one.
    assertThat(
            mailbox.await(
                "Platform operator security alert",
                operator.getEmail(),
                "reset with the break-glass command"))
        .isNotNull();
  }

  @Test
  void reset_unknownEmail_changesNothing() throws Exception {
    Cookie session = flow.signInFirstTime(operator.getEmail(), password);
    String unknown = TestData.email();

    assertThatIllegalStateException()
        .isThrownBy(() -> reset.reset(unknown))
        .withMessageContaining("nothing was changed")
        .withMessageNotContaining(unknown);

    assertThat(authenticators.isEnrolled(operator.getId())).isTrue();
    flow.refresh(session).andExpect(status().isOk());
    assertThat(
            jdbc.sql(
                    "select count(*) from platform_audit_events where action = ? and target_id = ?")
                .params(OperatorAuthenticatorReset.ACTION, operator.getId().toString())
                .query(Integer.class)
                .single())
        .isZero();
  }
}

package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.password.CompromisedPasswordChecker;
import org.springframework.security.authentication.password.CompromisedPasswordDecision;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * The first-operator command's use case against Postgres (KAN-164). The profile is on so the
 * command's beans exist; the command itself is replaced, since it would stop the test context.
 */
@SpringBootTest
@ActiveProfiles(OperatorSetupConfiguration.PROFILE)
@TestPropertySource(
    properties = {
      "spring.main.web-application-type=servlet",
      "dishpatch.operator-setup.email=unused@example.com",
      "dishpatch.operator-setup.name=Unused"
    })
@Import(PostgresContainerConfiguration.class)
class OperatorSetupIT {

  private static final String OPERATOR_PASSWORD = TestData.password();

  @Autowired private OperatorSetup setup;
  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private DataSource dataSource;
  @Autowired private SchemaOwner schemaOwner;

  // The real command would stop the application once it ran.
  @MockitoBean private OperatorSetupCommand command;

  // The Have I Been Pwned service is not called from tests.
  @MockitoBean private CompromisedPasswordChecker compromisedPasswords;

  @BeforeEach
  void passwordsAreNotCompromised() {
    given(compromisedPasswords.check(anyString()))
        .willReturn(new CompromisedPasswordDecision(false));
  }

  private final List<UUID> created = new ArrayList<>();

  @AfterEach
  void removeOperators() {
    if (!created.isEmpty()) {
      schemaOwner
          .jdbc()
          .sql("delete from platform_operators where id in (:ids)")
          .param("ids", created)
          .update();
    }
  }

  @Test
  void create_storesTheOperatorWithHashedPasswordAndAudits() {
    Operator operator = create(TestData.email(), true);

    Operator stored = operators.findById(operator.getId()).orElseThrow();
    assertThat(passwordEncoder.matches(OPERATOR_PASSWORD, stored.getPasswordHash())).isTrue();
    assertThat(
            JdbcClient.create(dataSource)
                .sql("select action from platform_audit_events where target_id = ?")
                .param(operator.getId().toString())
                .query(String.class)
                .list())
        .containsExactly("OPERATOR_CREATED");
  }

  @Test
  void create_whenAnOperatorExists_isRefusedUnlessForced() {
    create(TestData.email(), true);

    assertThatIllegalStateException()
        .isThrownBy(() ->
            setup.create(TestData.email(), TestData.fullName(), OPERATOR_PASSWORD, false, null))
        .withMessageContaining("force");
    assertThat(create(TestData.email(), true).getId()).isNotNull();
  }

  @Test
  void create_firstOperator_needsNoForce() {
    // Operators left by other tests would make this not the first.
    JdbcClient.create(dataSource).sql("delete from platform_operators").update();

    assertThat(create(TestData.email(), false).getId()).isNotNull();
  }

  @Test
  void create_weakPassword_isRefusedByThePasswordRules() {
    String tooShort = TestData.password().substring(0, PasswordPolicy.MIN_LENGTH - 1);

    assertThatThrownBy(
            () -> setup.create(TestData.email(), TestData.fullName(), tooShort, true, null))
        .isInstanceOf(DomainException.class);
  }

  @Test
  void create_laterOperator_getsTheLeastRoleUnlessOneIsGiven() {
    create(TestData.email(), true);

    assertThat(create(TestData.email(), true).getRole()).isEqualTo(OperatorRole.SUPPORT);
    assertThat(create(TestData.email(), true, OperatorRole.BILLING).getRole())
        .isEqualTo(OperatorRole.BILLING);
  }

  private Operator create(String email, boolean force) {
    return create(email, force, null);
  }

  private Operator create(String email, boolean force, OperatorRole role) {
    Operator operator = setup.create(email, TestData.fullName(), OPERATOR_PASSWORD, force, role);
    created.add(operator.getId());
    return operator;
  }
}

package dev.manish.dishpatch.identity.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.OperatorSignInFlow;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.json.JsonMapper;

/** Administrators list operators, and an operator reads their own account (KAN-321). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class OperatorDirectoryIT {

  private static final String OPERATORS = OperatorController.PATH;

  @Autowired private MockMvc mvc;
  @Autowired private JsonMapper json;
  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private SchemaOwner schemaOwner;
  @Autowired private Clock clock;

  private final String password = TestData.password();
  private Operator admin;
  private Operator colleague;

  @BeforeEach
  void createOperators() {
    removeOperators();
    admin = operator(OperatorRole.ADMIN);
    colleague = operator(OperatorRole.SUPPORT);
  }

  /** Operators are global, so the list is only predictable when this class starts from none. */
  @AfterEach
  void removeOperators() {
    schemaOwner.jdbc().sql("delete from platform_operators").update();
  }

  @Test
  void list_showsWhoHasAnAuthenticatorAndWhoIsSignedIn() throws Exception {
    signIn(colleague);

    createdYesterday(admin);

    read(admin, "?sort=createdAt,desc")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.page.totalElements").value(2))
        .andExpect(jsonPath("$.content[0].id").value(colleague.getId().toString()))
        .andExpect(jsonPath("$.content[0].name").value(colleague.getName()))
        .andExpect(jsonPath("$.content[0].email").value(colleague.getEmail()))
        .andExpect(jsonPath("$.content[0].role").value("SUPPORT"))
        .andExpect(jsonPath("$.content[0].status").value("ACTIVE"))
        .andExpect(jsonPath("$.content[0].authenticatorSetUp").value(true))
        .andExpect(jsonPath("$.content[0].signedIn").value(true))
        .andExpect(jsonPath("$.content[0].lastSignInAt").exists())
        .andExpect(jsonPath("$.content[0].createdAt").exists())
        .andExpect(jsonPath("$.content[1].id").value(admin.getId().toString()))
        .andExpect(jsonPath("$.content[1].authenticatorSetUp").value(false))
        .andExpect(jsonPath("$.content[1].signedIn").value(false))
        .andExpect(jsonPath("$.content[1].lastSignInAt").doesNotExist())
        .andExpect(content().string(not(containsString("password"))))
        .andExpect(content().string(not(containsString("secret"))));
  }

  /** Each way a session ends, as the refresh token table records it. */
  @ParameterizedTest
  @CsvSource({
    "revoked_at = now()",
    "used_at = now()",
    "expires_at = now() - interval '1 second'",
    "family_expires_at = now() - interval '1 second'",
    "second_step_passed = false"
  })
  void endedSession_isNotShownAsSignedIn(String ending) throws Exception {
    signIn(colleague);
    schemaOwner
        .jdbc()
        .sql("update operator_refresh_tokens set %s where operator_id = :id".formatted(ending))
        .param("id", colleague.getId())
        .update();

    read(admin, "/%s".formatted(colleague.getId()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.signedIn").value(false))
        .andExpect(jsonPath("$.authenticatorSetUp").value(true));
  }

  @Test
  void startedButUnconfirmedAuthenticator_isNotShownAsSetUp() throws Exception {
    signIn(colleague);
    schemaOwner
        .jdbc()
        .sql("update operator_totp_enrolments set confirmed_at = null where operator_id = :id")
        .param("id", colleague.getId())
        .update();

    read(admin, "/%s".formatted(colleague.getId()))
        .andExpect(jsonPath("$.authenticatorSetUp").value(false));
  }

  @Test
  void me_isOpenToEveryRole_whileTheListIsForAdministrators() throws Exception {
    read(colleague, "/me")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value(colleague.getName()))
        .andExpect(jsonPath("$.role").value("SUPPORT"));

    read(colleague, "").andExpect(status().isForbidden());
    read(colleague, "/%s".formatted(admin.getId())).andExpect(status().isForbidden());
  }

  @Test
  void list_sortsOnlyByAllowedProperties() throws Exception {
    read(admin, "?sort=passwordHash").andExpect(status().isBadRequest());
  }

  @Test
  void lock_isShownOnlyWhileItLasts() throws Exception {
    lock(colleague, Duration.ofHours(1));
    read(admin, "/%s".formatted(colleague.getId())).andExpect(jsonPath("$.lockedUntil").exists());

    lock(colleague, Duration.ofSeconds(-1));
    read(admin, "/%s".formatted(colleague.getId()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.lockedUntil").doesNotExist());
  }

  @Test
  void unknownOperator_isNotFound() throws Exception {
    read(admin, "/%s".formatted(UUID.randomUUID())).andExpect(status().isNotFound());
  }

  private void signIn(Operator operator) throws Exception {
    new OperatorSignInFlow(mvc, json).signInFirstTime(operator.getEmail(), password);
  }

  private ResultActions read(Operator caller, String path) throws Exception {
    return mvc.perform(
        MockMvcRequestBuilders.get(OPERATORS + path)
            .header("Authorization", "Bearer %s".formatted(token(caller))));
  }

  /** Sets the two operators' creation times apart, so their order is certain. */
  private void createdYesterday(Operator operator) {
    schemaOwner
        .jdbc()
        .sql("update platform_operators set created_at = :at where id = :id")
        .param("at", clock.instant().atOffset(ZoneOffset.UTC).minusDays(1))
        .param("id", operator.getId())
        .update();
  }

  private void lock(Operator operator, Duration fromNow) {
    schemaOwner
        .jdbc()
        .sql("update platform_operators set locked_until = :until where id = :id")
        .param("until", clock.instant().plus(fromNow).atOffset(ZoneOffset.UTC))
        .param("id", operator.getId())
        .update();
  }

  private String token(Operator caller) {
    return tokens.issueForOperator(caller.getId(), caller.getRole().tokenRoles()).value();
  }

  private Operator operator(OperatorRole role) {
    return operators.saveAndFlush(
        new Operator(
            TestData.email(), passwordEncoder.encode(password), TestData.fullName(), role));
  }
}

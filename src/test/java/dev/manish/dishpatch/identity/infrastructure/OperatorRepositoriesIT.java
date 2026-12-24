package dev.manish.dishpatch.identity.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.identity.application.ExpiredTokenCleanup;
import dev.manish.dishpatch.identity.domain.ActorType;
import dev.manish.dishpatch.identity.domain.AuditEntry;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRefreshToken;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.PlatformAuditEntry;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Maps platform operators, their refresh tokens and the platform audit log against the real schema
 * (KAN-154). No tenant is bound: these tables belong to no tenant.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class OperatorRepositoriesIT {

  private static final String OPERATOR_PASSWORD_HASH =
      "{bcrypt}$2a$12$%s".formatted(TestData.secret("", 53));
  private static final Instant NOW = Instant.parse("2026-12-20T12:00:00Z");

  @Autowired private OperatorRepository operators;
  @Autowired private OperatorRefreshTokenRepository tokens;
  @Autowired private PlatformAuditEntryRepository platformAudit;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;
  @Autowired private SchemaOwner schemaOwner;
  @Autowired private ExpiredTokenCleanup.ExpiredTokens expiredTokens;

  private final List<UUID> created = new ArrayList<>();
  private JdbcClient jdbc;

  @BeforeEach
  void connect() {
    jdbc = JdbcClient.create(dataSource);
  }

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
  void operator_isStoredWithNormalizedEmailAndDefaults() {
    String email = TestData.email();
    Operator saved =
        save(
            new Operator(
                "%s ".formatted(email.toUpperCase(Locale.ROOT)),
                OPERATOR_PASSWORD_HASH,
                " Olga ",
                OperatorRole.ADMIN));

    Operator found = operators.findByEmail(email).orElseThrow();
    assertThat(found.getId()).isEqualTo(saved.getId());
    assertThat(found.getName()).isEqualTo("Olga");
    assertThat(found.getRole()).isEqualTo(OperatorRole.ADMIN);
    assertThat(found.getStatus()).isEqualTo(UserStatus.ACTIVE);
    assertThat(found.getFailedLoginCount()).isZero();
    assertThat(found.getLockedUntil()).isEmpty();
    assertThat(found.getLastSignInAt()).isEmpty();
    assertThat(found.getVersion()).isZero();
    assertThat(operators.existsBy()).isTrue();
  }

  @Test
  void operator_changesAreSavedWithNextVersion() {
    Operator saved =
        save(new Operator(TestData.email(), OPERATOR_PASSWORD_HASH, "Olga", OperatorRole.ADMIN));
    String newHash = "{noop}%s".formatted(TestData.password());

    transaction.executeWithoutResult(status -> {
      Operator operator = operators.findById(saved.getId()).orElseThrow();
      operator.changePassword(newHash);
      operator.signedIn(NOW);
      operator.disable();
    });
    Operator disabled = operators.findById(saved.getId()).orElseThrow();
    assertThat(disabled.getPasswordHash()).isEqualTo(newHash);
    assertThat(disabled.getLastSignInAt()).contains(NOW);
    assertThat(disabled.getStatus()).isEqualTo(UserStatus.DISABLED);
    assertThat(disabled.getVersion()).isEqualTo(1);

    transaction.executeWithoutResult(
        status -> operators.findById(saved.getId()).orElseThrow().enable());
    assertThat(operators.findById(saved.getId()).orElseThrow().getStatus())
        .isEqualTo(UserStatus.ACTIVE);
  }

  @Test
  void operator_takenEmailOrUnknownRole_isRefused() {
    String email = TestData.email();
    save(new Operator(email, OPERATOR_PASSWORD_HASH, "Olga", OperatorRole.ADMIN));

    assertThatThrownBy(() ->
            save(
                new Operator(
                    email.toUpperCase(), OPERATOR_PASSWORD_HASH, "Other", OperatorRole.ADMIN)))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("uq_platform_operators_email");
    assertThatThrownBy(() ->
            jdbc.sql(
                    """
                    insert into platform_operators (id, email, password_hash, name, role)
                    values (?, ?, ?, 'X', 'OWNER')
                    """)
                .params(UUID.randomUUID(), TestData.email(), OPERATOR_PASSWORD_HASH)
                .update())
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("ck_platform_operators_role");
  }

  @Test
  void refreshTokens_areFoundByHashAndRevokedByFamilyOrOperator() {
    Operator operator =
        save(new Operator(TestData.email(), OPERATOR_PASSWORD_HASH, "Olga", OperatorRole.ADMIN));
    UUID family = UUID.randomUUID();
    String first = TestData.hex(64);
    String second = TestData.hex(64);
    String other = TestData.hex(64);
    transaction.executeWithoutResult(status -> {
      tokens.save(
          new OperatorRefreshToken(
              operator.getId(),
              family,
              first,
              NOW.plusSeconds(60),
              NOW.plusSeconds(60),
              true,
              NOW));
      tokens.save(
          new OperatorRefreshToken(
              operator.getId(),
              family,
              second,
              NOW.plusSeconds(60),
              NOW.plusSeconds(60),
              true,
              NOW));
      tokens.save(
          new OperatorRefreshToken(
              operator.getId(),
              UUID.randomUUID(),
              other,
              NOW.plusSeconds(60),
              NOW.plusSeconds(60),
              true,
              NOW));
    });

    transaction.executeWithoutResult(status -> {
      OperatorRefreshToken token = tokens.findLockedByTokenHash(first).orElseThrow();
      assertThat(token.getOperatorId()).isEqualTo(operator.getId());
      assertThat(token.getFamilyId()).isEqualTo(family);
      assertThat(token.getExpiresAt()).isEqualTo(NOW.plusSeconds(60));
      assertThat(token.getUsedAt()).isEmpty();
      token.markUsed(NOW);
    });
    Integer revokedInFamily = transaction.execute(status -> tokens.revokeFamily(family, NOW));
    Integer revokedForOperator =
        transaction.execute(status -> tokens.revokeAllForOperator(operator.getId(), NOW));

    assertThat(revokedInFamily).isEqualTo(2);
    assertThat(revokedForOperator).isEqualTo(1);
    transaction.executeWithoutResult(status -> {
      OperatorRefreshToken used = tokens.findLockedByTokenHash(first).orElseThrow();
      assertThat(used.getUsedAt()).contains(NOW);
      assertThat(used.getRevokedAt()).contains(NOW);
    });
    transaction.executeWithoutResult(
        status -> tokens.findLockedByTokenHash(other).orElseThrow().revoke(NOW.plusSeconds(1)));
  }

  @Test
  void expiredOperatorTokens_areRemovedByTheNightlyCleanup() {
    Operator operator =
        save(new Operator(TestData.email(), OPERATOR_PASSWORD_HASH, "Olga", OperatorRole.ADMIN));
    String expired = TestData.hex(64);
    String live = TestData.hex(64);
    transaction.executeWithoutResult(status -> {
      tokens.save(
          new OperatorRefreshToken(
              operator.getId(), UUID.randomUUID(), expired, NOW, NOW, true, NOW));
      tokens.save(
          new OperatorRefreshToken(
              operator.getId(),
              UUID.randomUUID(),
              live,
              NOW.plusSeconds(3600),
              NOW.plusSeconds(3600),
              true,
              NOW));
    });

    expiredTokens.removeExpiredBefore(NOW.plusSeconds(1));

    assertThat(
            jdbc.sql("select token_hash from operator_refresh_tokens where operator_id = ?")
                .param(operator.getId())
                .query(String.class)
                .list())
        .containsExactly(live);
  }

  @Test
  void platformAudit_isAppendOnly() {
    String target = UUID.randomUUID().toString();
    UUID actor = UUID.randomUUID();
    PlatformAuditEntry saved =
        platformAudit.save(
            new PlatformAuditEntry(
                new AuditEvent("PLAN_CHANGED", AuditEvent.Outcome.SUCCESS, null, "plan", target),
                actor,
                ActorType.OPERATOR,
                new AuditEntry.RequestDetails(TestData.ipv4(), "curl", "req-1")));

    PlatformAuditEntry found =
        platformAudit.findByTargetId(target, PageRequest.of(0, 5)).getContent().getFirst();
    assertThat(found.getId()).isEqualTo(saved.getId());
    assertThat(found.getActorId()).contains(actor);
    assertThat(found.getRequest().userAgent()).isEqualTo("curl");
    assertThatThrownBy(() ->
            jdbc.sql("update platform_audit_events set action = 'X_CHANGED' where id = ?")
                .param(saved.getId())
                .update())
        .hasMessageContaining("permission denied for table platform_audit_events");
    assertThatThrownBy(() ->
            jdbc.sql("delete from platform_audit_events where id = ?")
                .param(saved.getId())
                .update())
        .hasMessageContaining("permission denied for table platform_audit_events");
  }

  private Operator save(Operator operator) {
    Operator saved = operators.saveAndFlush(operator);
    created.add(saved.getId());
    return saved;
  }
}

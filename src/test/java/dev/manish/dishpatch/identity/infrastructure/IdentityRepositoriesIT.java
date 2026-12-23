package dev.manish.dishpatch.identity.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.identity.application.ExpiredTokenCleanup;
import dev.manish.dishpatch.identity.domain.EmailChange;
import dev.manish.dishpatch.identity.domain.PasswordResetToken;
import dev.manish.dishpatch.identity.domain.RefreshToken;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Maps users, roles and tokens against the real schema. Each step runs in its own committed
 * transaction for a bound tenant, as application code does, and each test removes its two tenants
 * and their rows afterwards.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class IdentityRepositoriesIT {

  private static final String HASH = "{bcrypt}$2a$12$" + TestData.secret("", 53);
  private static final Instant NOW = Instant.parse("2026-12-18T12:00:00Z");

  @Autowired private UserRepository users;
  @Autowired private RefreshTokenRepository refreshTokens;
  @Autowired private PasswordResetTokenRepository resetTokens;
  @Autowired private EmailChangeRepository emailChanges;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;
  @Autowired private SchemaOwner schemaOwner;
  @Autowired private ExpiredTokenCleanup.ExpiredTokens expiredTokens;

  private JdbcClient jdbc;
  private UUID tenantId;
  private UUID otherTenantId;
  private final String email = TestData.email();

  @BeforeEach
  void createTenants() {
    jdbc = JdbcClient.create(dataSource);
    tenantId = tenant();
    otherTenantId = tenant();
  }

  @AfterEach
  void removeTenants() {
    List<UUID> ids = List.of(tenantId, otherTenantId);
    schemaOwner
        .jdbc()
        .sql("delete from users where tenant_id in (:ids)")
        .param("ids", ids)
        .update();
    schemaOwner.jdbc().sql("delete from tenants where id in (:ids)").param("ids", ids).update();
  }

  @Test
  void save_newUser_storesNormalizedEmailRoleTenantAndDefaults() {
    UUID id = saveUser(tenantId, "  " + email.toUpperCase(Locale.ROOT) + " ", Role.CUSTOMER);

    User found = inTenant(tenantId, s -> users.findByEmail(email).orElseThrow());
    assertThat(found.getId()).isEqualTo(id);
    assertThat(found.getId().version()).isEqualTo(7);
    assertThat(found.getEmail()).isEqualTo(email);
    assertThat(found.getPasswordHash()).isEqualTo(HASH);
    assertThat(found.getStatus()).isEqualTo(UserStatus.ACTIVE);
    assertThat(found.getEmailVerifiedAt()).isEmpty();
    assertThat(found.getRoles()).containsExactly(Role.CUSTOMER);
    assertThat(found.getCreatedAt()).isNotNull();
    assertThat(storedTenant("users", id)).isEqualTo(tenantId);
  }

  @Test
  void findByEmail_inAnotherTenant_findsNothing() {
    saveUser(tenantId, email, Role.CUSTOMER);

    Optional<User> found = inTenant(otherTenantId, s -> users.findByEmail(email));
    assertThat(found).isEmpty();
  }

  @Test
  void save_sameEmailInAnotherTenant_isAnotherUser() {
    saveUser(tenantId, email, Role.CUSTOMER);
    saveUser(otherTenantId, email.toUpperCase(Locale.ROOT), Role.CUSTOMER);

    assertThat(count("users")).isEqualTo(2);
  }

  @Test
  void save_duplicateEmailInTenant_isRejected() {
    saveUser(tenantId, email, Role.CUSTOMER);

    assertThatThrownBy(() ->
            inTenant(
                tenantId,
                s ->
                    users.save(
                        new User(
                            email.toUpperCase(Locale.ROOT), HASH, "Ana Again", Role.CUSTOMER))))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("uq_users_tenant_id_email");
  }

  @Test
  void grant_aloneRaisesVersion() {
    UUID id = saveUser(tenantId, email, Role.STAFF);

    inTenant(
        tenantId,
        s -> {
          users.findById(id).orElseThrow().grant(Role.MANAGER);
          return null;
        });

    User reloaded = inTenant(tenantId, s -> users.findByEmail(email).orElseThrow());
    assertThat(reloaded.getRoles()).containsExactlyInAnyOrder(Role.STAFF, Role.MANAGER);
    assertThat(reloaded.getVersion()).isEqualTo(1);
  }

  @Test
  void revoke_aloneRaisesVersion() {
    UUID id = saveUser(tenantId, email, Role.STAFF);
    inTenant(
        tenantId,
        s -> {
          users.findById(id).orElseThrow().grant(Role.MANAGER);
          return null;
        });

    inTenant(
        tenantId,
        s -> {
          users.findById(id).orElseThrow().revoke(Role.STAFF);
          return null;
        });

    User reloaded = inTenant(tenantId, s -> users.findByEmail(email).orElseThrow());
    assertThat(reloaded.getRoles()).containsExactly(Role.MANAGER);
    assertThat(reloaded.getVersion()).isEqualTo(2);
  }

  @Test
  void update_rolesPasswordAndStatus_areStoredAndRaiseVersion() {
    UUID id = saveUser(tenantId, email, Role.STAFF);
    String newHash = "{bcrypt}$2a$12$" + TestData.secret("", 53);

    inTenant(
        tenantId,
        s -> {
          User user = users.findById(id).orElseThrow();
          user.grant(Role.MANAGER);
          user.grant(Role.MANAGER);
          user.revoke(Role.STAFF);
          user.changePassword(newHash);
          user.markEmailVerified(NOW);
          user.disable();
          return null;
        });

    User reloaded = inTenant(tenantId, s -> users.findByEmail(email).orElseThrow());
    assertThat(reloaded.getRoles()).containsExactly(Role.MANAGER);
    assertThat(reloaded.getPasswordHash()).isEqualTo(newHash);
    assertThat(reloaded.getEmailVerifiedAt()).contains(NOW);
    assertThat(reloaded.getStatus()).isEqualTo(UserStatus.DISABLED);
    assertThat(reloaded.getVersion()).isEqualTo(1);
    assertThat(
            jdbc.sql("select role from user_roles where user_id = :id")
                .param("id", id)
                .query(String.class)
                .list())
        .containsExactly("MANAGER");
  }

  @Test
  void insert_roleWithAnotherTenantsUser_isRejectedByTheCompositeKey() {
    UUID id = saveUser(tenantId, email, Role.CUSTOMER);

    assertThatThrownBy(() ->
            jdbc.sql(
                    "insert into user_roles (id, tenant_id, user_id, role)"
                        + " values (:id, :tenant, :user, 'OWNER')")
                .param("id", UUID.randomUUID())
                .param("tenant", otherTenantId)
                .param("user", id)
                .update())
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("fk_user_roles_tenant_id_user_id");
  }

  @Test
  void refreshToken_savedAndRetired_isFoundByHashWithItsState() {
    UUID userId = saveUser(tenantId, email, Role.CUSTOMER);
    UUID family = UUID.randomUUID();
    final String tokenHash = TestData.hex(64);
    final UUID id =
        inTenant(
            tenantId,
            s ->
                refreshTokens
                    .save(new RefreshToken(userId, family, tokenHash, later(), later()))
                    .getId());

    inTenant(
        tenantId,
        s -> {
          RefreshToken token = refreshTokens.findByTokenHash(tokenHash).orElseThrow();
          token.markUsed(NOW);
          token.revoke(NOW.plusSeconds(1));
          return null;
        });

    RefreshToken found =
        inTenant(tenantId, s -> refreshTokens.findByTokenHash(tokenHash).orElseThrow());
    assertThat(found.getUserId()).isEqualTo(userId);
    assertThat(found.getFamilyId()).isEqualTo(family);
    assertThat(found.getTokenHash()).isEqualTo(tokenHash);
    assertThat(found.getExpiresAt()).isEqualTo(later());
    assertThat(found.getUsedAt()).contains(NOW);
    assertThat(found.getRevokedAt()).contains(NOW.plusSeconds(1));
    assertThat(storedTenant("refresh_tokens", id)).isEqualTo(tenantId);
    Optional<RefreshToken> unknown =
        inTenant(tenantId, s -> refreshTokens.findByTokenHash(TestData.hex(64)));
    Optional<RefreshToken> elsewhere =
        inTenant(otherTenantId, s -> refreshTokens.findByTokenHash(tokenHash));
    assertThat(unknown).isEmpty();
    assertThat(elsewhere).isEmpty();
  }

  @Test
  void refreshToken_hashNotHex_isRejected() {
    UUID userId = saveUser(tenantId, email, Role.CUSTOMER);

    assertThatThrownBy(() ->
            inTenant(
                tenantId,
                s ->
                    refreshTokens.save(
                        new RefreshToken(
                            userId, UUID.randomUUID(), "plain-token", later(), later()))))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("ck_refresh_tokens_token_hash");
  }

  @Test
  void passwordResetToken_savedAndUsed_isFoundByHash() {
    UUID userId = saveUser(tenantId, email, Role.CUSTOMER);
    final String tokenHash = TestData.hex(64);
    final UUID id =
        inTenant(
            tenantId,
            s -> resetTokens.save(new PasswordResetToken(userId, tokenHash, later())).getId());

    inTenant(
        tenantId,
        s -> {
          resetTokens.findByTokenHash(tokenHash).orElseThrow().markUsed(NOW);
          return null;
        });

    PasswordResetToken found =
        inTenant(tenantId, s -> resetTokens.findByTokenHash(tokenHash).orElseThrow());
    assertThat(found.getUserId()).isEqualTo(userId);
    assertThat(found.getTokenHash()).isEqualTo(tokenHash);
    assertThat(found.getExpiresAt()).isEqualTo(later());
    assertThat(found.getUsedAt()).contains(NOW);
    assertThat(storedTenant("password_reset_tokens", id)).isEqualTo(tenantId);
    Optional<PasswordResetToken> elsewhere =
        inTenant(otherTenantId, s -> resetTokens.findByTokenHash(tokenHash));
    assertThat(elsewhere).isEmpty();
  }

  @Test
  void expiredTokens_removesOnlyExpiredTokensOfEveryKindInEveryTenant() {
    UUID ana = saveUser(tenantId, email, Role.CUSTOMER);
    UUID bo = saveUser(otherTenantId, TestData.email(), Role.CUSTOMER);
    UUID family = UUID.randomUUID();
    String keptRefresh = TestData.hex(64);
    String keptReset = TestData.hex(64);
    String keptChange = TestData.hex(64);
    inTenant(
        tenantId,
        s -> {
          refreshTokens.save(new RefreshToken(ana, family, TestData.hex(64), NOW, NOW));
          refreshTokens.save(new RefreshToken(ana, family, keptRefresh, later(), later()));
          resetTokens.save(new PasswordResetToken(ana, TestData.hex(64), NOW));
          resetTokens.save(new PasswordResetToken(ana, keptReset, later()));
          EmailChange expired = new EmailChange(ana, email, TestData.email(), NOW);
          expired.issueToken(TestData.hex(64));
          emailChanges.save(expired);
          EmailChange pending = new EmailChange(ana, email, TestData.email(), later());
          pending.issueToken(keptChange);
          emailChanges.save(pending);
          return null;
        });
    inTenant(
        otherTenantId,
        s ->
            refreshTokens.save(
                new RefreshToken(bo, UUID.randomUUID(), TestData.hex(64), NOW, NOW)));

    // At least: the delete spans every tenant in the shared test database, not only these two.
    assertThat(expiredTokens.removeExpiredBefore(NOW.plusSeconds(1))).isGreaterThanOrEqualTo(4);

    assertThat(hashes("refresh_tokens")).containsExactly(keptRefresh);
    assertThat(hashes("password_reset_tokens")).containsExactly(keptReset);
    assertThat(hashes("email_changes")).containsExactly(keptChange);
  }

  @Test
  void expiredTokenCleanup_isScheduledNightly() {
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() ->
            assertThat(
                    jdbc.sql("SELECT count(*) FROM scheduled_tasks WHERE task_name = ?")
                        .param(ExpiredTokenCleanup.TASK_NAME)
                        .query(Long.class)
                        .single())
                .isEqualTo(1L));
  }

  @Test
  void deleteUser_removesTheirRolesAndTokens() {
    UUID userId = saveUser(tenantId, email, Role.CUSTOMER);
    inTenant(
        tenantId,
        s -> {
          refreshTokens.save(
              new RefreshToken(userId, UUID.randomUUID(), TestData.hex(64), later(), later()));
          resetTokens.save(new PasswordResetToken(userId, TestData.hex(64), later()));
          return null;
        });

    jdbc.sql("delete from users where id = :id").param("id", userId).update();

    assertThat(count("user_roles")).isZero();
    assertThat(count("refresh_tokens")).isZero();
    assertThat(count("password_reset_tokens")).isZero();
  }

  @Test
  void deleteTenant_withUsers_isRestricted() {
    saveUser(tenantId, email, Role.CUSTOMER);

    assertThatThrownBy(() ->
            schemaOwner
                .jdbc()
                .sql("delete from tenants where id = :id")
                .param("id", tenantId)
                .update())
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("fk_users_tenant_id");
  }

  /**
   * Runs one committed transaction for a tenant, bound before the transaction starts, as the tenant
   * filter does for a request.
   */
  @SuppressWarnings("try")
  private <T> T inTenant(UUID tenant, TransactionCallback<T> work) {
    try (TenantContext.Scope scope = TenantContext.open(tenant)) {
      return transaction.execute(work);
    }
  }

  private UUID saveUser(UUID tenant, String address, Role role) {
    return inTenant(tenant, s -> users.save(new User(address, HASH, "Ana", role)).getId());
  }

  private UUID tenant() {
    UUID id = UUID.randomUUID();
    String slug = "id-" + id.toString().substring(0, 8);
    jdbc.sql("insert into tenants (id, slug, name) values (:id, :slug, :slug)")
        .param("id", id)
        .param("slug", slug)
        .update();
    return id;
  }

  private UUID storedTenant(String table, UUID id) {
    return jdbc.sql("select tenant_id from " + table + " where id = :id")
        .param("id", id)
        .query(UUID.class)
        .single();
  }

  private static Instant later() {
    return NOW.plus(30, ChronoUnit.DAYS);
  }

  private long count(String table) {
    return jdbc.sql("select count(*) from " + table + " where tenant_id in (:ids)")
        .param("ids", List.of(tenantId, otherTenantId))
        .query(Long.class)
        .single();
  }

  private List<String> hashes(String table) {
    return jdbc.sql("select token_hash from " + table + " where tenant_id in (:ids)")
        .param("ids", List.of(tenantId, otherTenantId))
        .query(String.class)
        .list();
  }
}

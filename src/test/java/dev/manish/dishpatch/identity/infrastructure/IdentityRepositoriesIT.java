package dev.manish.dishpatch.identity.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.identity.application.ExpiredTokenCleanup;
import dev.manish.dishpatch.identity.domain.PasswordResetToken;
import dev.manish.dishpatch.identity.domain.RefreshToken;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * Maps users, roles and tokens against the real schema. Each test runs in a transaction that is
 * rolled back.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
@Transactional
class IdentityRepositoriesIT {

  private static final String HASH =
      "{bcrypt}$2a$12$abcdefghijklmnopqrstuuabcdefghijklmnopqrstuvwxyz01234";
  private static final Instant NOW = Instant.parse("2026-12-18T12:00:00Z");

  @Autowired private UserRepository users;
  @Autowired private RefreshTokenRepository refreshTokens;
  @Autowired private PasswordResetTokenRepository resetTokens;
  @Autowired private EntityManager entityManager;
  @Autowired private DataSource dataSource;
  @Autowired private ExpiredTokenCleanup.ExpiredTokens expiredTokens;

  private JdbcClient jdbc;
  private UUID tenantId;
  private UUID otherTenantId;

  @BeforeEach
  void createTenants() {
    jdbc = JdbcClient.create(dataSource);
    tenantId = tenant("pasta-place");
    otherTenantId = tenant("taco-stand");
  }

  @Test
  void save_newUser_storesNormalizedEmailRoleAndDefaults() {
    User user = users.save(new User(tenantId, "  Ana@Example.COM ", HASH, "Ana", Role.CUSTOMER));
    entityManager.flush();
    entityManager.clear();

    User found = users.findByTenantIdAndEmail(tenantId, "ana@example.com").orElseThrow();
    assertThat(found.getId()).isEqualTo(user.getId());
    assertThat(found.getId().version()).isEqualTo(7);
    assertThat(found.getEmail()).isEqualTo("ana@example.com");
    assertThat(found.getPasswordHash()).isEqualTo(HASH);
    assertThat(found.getStatus()).isEqualTo(UserStatus.ACTIVE);
    assertThat(found.getEmailVerifiedAt()).isEmpty();
    assertThat(found.getRoles()).containsExactly(Role.CUSTOMER);
    assertThat(found.getCreatedAt()).isNotNull();
    assertThat(users.findByTenantIdAndEmail(otherTenantId, "ana@example.com")).isEmpty();
  }

  @Test
  void save_sameEmailInAnotherTenant_isAnotherUser() {
    users.save(new User(tenantId, "ana@example.com", HASH, "Ana", Role.CUSTOMER));
    users.save(new User(otherTenantId, "ANA@example.com", HASH, "Ana", Role.CUSTOMER));

    entityManager.flush();

    assertThat(count("users")).isEqualTo(2);
  }

  @Test
  void save_duplicateEmailInTenant_isRejected() {
    users.save(new User(tenantId, "ana@example.com", HASH, "Ana", Role.CUSTOMER));
    entityManager.flush();
    users.save(new User(tenantId, "Ana@Example.com", HASH, "Ana Again", Role.CUSTOMER));

    assertThatThrownBy(entityManager::flush)
        .isInstanceOf(ConstraintViolationException.class)
        .hasMessageContaining("uq_users_tenant_id_email");
  }

  @Test
  void grant_aloneRaisesVersion() {
    User user = users.save(new User(tenantId, "gil@example.com", HASH, "Gil", Role.STAFF));
    entityManager.flush();

    user.grant(Role.MANAGER);
    entityManager.flush();
    entityManager.clear();

    User reloaded = users.findById(user.getId()).orElseThrow();
    assertThat(reloaded.getRoles()).containsExactlyInAnyOrder(Role.STAFF, Role.MANAGER);
    assertThat(reloaded.getVersion()).isEqualTo(1);
  }

  @Test
  void revoke_aloneRaisesVersion() {
    User user = users.save(new User(tenantId, "rae@example.com", HASH, "Rae", Role.STAFF));
    user.grant(Role.MANAGER);
    entityManager.flush();
    final long before = user.getVersion();

    user.revoke(Role.STAFF);
    entityManager.flush();
    entityManager.clear();

    User reloaded = users.findById(user.getId()).orElseThrow();
    assertThat(reloaded.getRoles()).containsExactly(Role.MANAGER);
    assertThat(reloaded.getVersion()).isEqualTo(before + 1);
  }

  @Test
  void update_rolesPasswordAndStatus_areStoredAndRaiseVersion() {
    User user = users.save(new User(tenantId, "sam@example.com", HASH, "Sam", Role.STAFF));
    entityManager.flush();

    user.grant(Role.MANAGER);
    user.grant(Role.MANAGER);
    user.revoke(Role.STAFF);
    user.changePasswordHash("{bcrypt}new");
    user.markEmailVerified(NOW);
    user.disable();
    entityManager.flush();
    entityManager.clear();

    User reloaded = users.findById(user.getId()).orElseThrow();
    assertThat(reloaded.getRoles()).containsExactly(Role.MANAGER);
    assertThat(reloaded.getPasswordHash()).isEqualTo("{bcrypt}new");
    assertThat(reloaded.getEmailVerifiedAt()).contains(NOW);
    assertThat(reloaded.getStatus()).isEqualTo(UserStatus.DISABLED);
    assertThat(reloaded.getVersion()).isEqualTo(1);
    assertThat(
            jdbc.sql("select role from user_roles where user_id = :id")
                .param("id", user.getId())
                .query(String.class)
                .list())
        .containsExactly("MANAGER");
  }

  @Test
  void insert_roleWithAnotherTenantsUser_isRejectedByTheCompositeKey() {
    User user = users.save(new User(tenantId, "ana@example.com", HASH, "Ana", Role.CUSTOMER));
    entityManager.flush();

    assertThatThrownBy(() ->
            jdbc.sql(
                    "insert into user_roles (id, tenant_id, user_id, role)"
                        + " values (:id, :tenant, :user, 'OWNER')")
                .param("id", UUID.randomUUID())
                .param("tenant", otherTenantId)
                .param("user", user.getId())
                .update())
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("fk_user_roles_tenant_id_user_id");
  }

  @Test
  void refreshToken_savedAndRetired_isFoundByHashWithItsState() {
    User user = users.save(new User(tenantId, "ana@example.com", HASH, "Ana", Role.CUSTOMER));
    UUID family = UUID.randomUUID();
    RefreshToken token =
        refreshTokens.save(new RefreshToken(tenantId, user.getId(), family, hash('a'), later()));
    entityManager.flush();

    token.markUsed(NOW);
    token.revoke(NOW.plusSeconds(1));
    entityManager.flush();
    entityManager.clear();

    RefreshToken found = refreshTokens.findByTokenHash(hash('a')).orElseThrow();
    assertThat(found.getTenantId()).isEqualTo(tenantId);
    assertThat(found.getUserId()).isEqualTo(user.getId());
    assertThat(found.getFamilyId()).isEqualTo(family);
    assertThat(found.getTokenHash()).isEqualTo(hash('a'));
    assertThat(found.getExpiresAt()).isEqualTo(later());
    assertThat(found.getUsedAt()).contains(NOW);
    assertThat(found.getRevokedAt()).contains(NOW.plusSeconds(1));
    assertThat(refreshTokens.findByTokenHash(hash('b'))).isEmpty();
  }

  @Test
  void refreshToken_hashNotHex_isRejected() {
    User user = users.save(new User(tenantId, "ana@example.com", HASH, "Ana", Role.CUSTOMER));
    refreshTokens.save(
        new RefreshToken(tenantId, user.getId(), UUID.randomUUID(), "plain-token", later()));

    assertThatThrownBy(entityManager::flush)
        .isInstanceOf(ConstraintViolationException.class)
        .hasMessageContaining("ck_refresh_tokens_token_hash");
  }

  @Test
  void passwordResetToken_savedAndUsed_isFoundByHash() {
    User user = users.save(new User(tenantId, "ana@example.com", HASH, "Ana", Role.CUSTOMER));
    PasswordResetToken token =
        resetTokens.save(new PasswordResetToken(tenantId, user.getId(), hash('c'), later()));
    entityManager.flush();

    token.markUsed(NOW);
    entityManager.flush();
    entityManager.clear();

    PasswordResetToken found = resetTokens.findByTokenHash(hash('c')).orElseThrow();
    assertThat(found.getTenantId()).isEqualTo(tenantId);
    assertThat(found.getUserId()).isEqualTo(user.getId());
    assertThat(found.getTokenHash()).isEqualTo(hash('c'));
    assertThat(found.getExpiresAt()).isEqualTo(later());
    assertThat(found.getUsedAt()).contains(NOW);
  }

  @Test
  void expiredTokens_removesOnlyExpiredTokensOfBothKinds() {
    User user = users.save(new User(tenantId, "ana@example.com", HASH, "Ana", Role.CUSTOMER));
    UUID family = UUID.randomUUID();
    refreshTokens.save(new RefreshToken(tenantId, user.getId(), family, hash('1'), NOW));
    refreshTokens.save(new RefreshToken(tenantId, user.getId(), family, hash('2'), later()));
    resetTokens.save(new PasswordResetToken(tenantId, user.getId(), hash('3'), NOW));
    resetTokens.save(new PasswordResetToken(tenantId, user.getId(), hash('4'), later()));
    entityManager.flush();

    assertThat(expiredTokens.removeExpiredBefore(NOW.plusSeconds(1))).isEqualTo(2);

    assertThat(hashes("refresh_tokens")).containsExactly(hash('2'));
    assertThat(hashes("password_reset_tokens")).containsExactly(hash('4'));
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
    User user = users.save(new User(tenantId, "ana@example.com", HASH, "Ana", Role.CUSTOMER));
    refreshTokens.save(
        new RefreshToken(tenantId, user.getId(), UUID.randomUUID(), hash('5'), later()));
    resetTokens.save(new PasswordResetToken(tenantId, user.getId(), hash('6'), later()));
    entityManager.flush();

    jdbc.sql("delete from users where id = :id").param("id", user.getId()).update();

    assertThat(count("user_roles")).isZero();
    assertThat(count("refresh_tokens")).isZero();
    assertThat(count("password_reset_tokens")).isZero();
  }

  @Test
  void deleteTenant_withUsers_isRestricted() {
    users.save(new User(tenantId, "ana@example.com", HASH, "Ana", Role.CUSTOMER));
    entityManager.flush();

    assertThatThrownBy(
            () -> jdbc.sql("delete from tenants where id = :id").param("id", tenantId).update())
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("fk_users_tenant_id");
  }

  private UUID tenant(String slug) {
    UUID id = UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (:id, :slug, :slug)")
        .param("id", id)
        .param("slug", slug)
        .update();
    return id;
  }

  private static String hash(char digit) {
    return String.valueOf(digit).repeat(64);
  }

  private static Instant later() {
    return NOW.plus(30, ChronoUnit.DAYS);
  }

  private long count(String table) {
    return jdbc.sql("select count(*) from " + table).query(Long.class).single();
  }

  private List<String> hashes(String table) {
    return jdbc.sql("select token_hash from " + table).query(String.class).list();
  }
}

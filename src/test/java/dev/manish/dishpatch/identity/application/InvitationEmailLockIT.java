package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.identity.InvitationMail;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.PasswordResetToken;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Work on a user's reset links that runs while the user is deleted, as when an invitation is
 * revoked, waits for the delete instead of deadlocking with it: everything takes the user's row
 * before its tokens.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
// The scope variables are only closed, never read, which javac's "try" lint reports.
@SuppressWarnings("try")
class InvitationEmailLockIT {

  private static final Duration WAIT = Duration.ofSeconds(10);

  @Autowired private TenantRepository tenants;
  @Autowired private UserRepository users;
  @Autowired private PasswordResetTokenRepository tokens;
  @Autowired private PasswordEmails emails;
  @Autowired private PasswordResets resets;
  @Autowired private InvitationProperties invitations;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;

  private Tenant tenant;

  @BeforeEach
  void createTenant() {
    tenant = tenants.save(new Tenant("lock-%s".formatted(UUID.randomUUID()), "Lock order"));
  }

  @Test
  void issueInvitation_whileTheUserIsBeingDeleted_waitsAndSendsNothing() throws Exception {
    String tokenValue = OpaqueTokens.generate();
    UUID userId = invitedStaff(tokenValue);

    try (HeldDelete delete = holdDelete(userId)) {
      CompletableFuture<Optional<InvitationMail>> email =
          CompletableFuture.supplyAsync(
              () -> inTenant(() -> emails.issueInvitation(userId, invitations)));
      delete.releaseOnceTheUserLockIsAwaited();

      assertThat(delete.rows()).isEqualTo(1);
      assertThat(email.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isEmpty();
    }
  }

  @Test
  void reset_whileTheUserIsBeingDeleted_waitsOnTheUserAndRefusesTheToken() throws Exception {
    String tokenValue = OpaqueTokens.generate();
    UUID userId = invitedStaff(tokenValue);

    try (HeldDelete delete = holdDelete(userId)) {
      CompletableFuture<Void> reset =
          CompletableFuture.runAsync(() ->
              inTenant(() -> {
                resets.reset(tokenValue, TestData.password());
                return null;
              }));
      delete.releaseOnceTheUserLockIsAwaited();

      assertThat(delete.rows()).isEqualTo(1);
      assertThat(reset)
          .failsWithin(WAIT)
          .withThrowableOfType(ExecutionException.class)
          .havingCause()
          .isInstanceOfSatisfying(
              DomainException.class,
              e -> assertThat(e.code()).isEqualTo(IdentityErrorCode.INVALID_RESET_TOKEN));
    }
  }

  private UUID invitedStaff(String tokenValue) {
    return inTenant(() ->
        transactions.execute(status -> {
          User user = new User(TestData.email(), "{noop}x", TestData.fullName(), Role.STAFF);
          user.markInvited(Instant.now());
          UUID id = users.save(user).getId();
          tokens.save(
              new PasswordResetToken(
                  id, OpaqueTokens.hash(tokenValue), Instant.now().plus(Duration.ofDays(1))));
          return id;
        }));
  }

  /**
   * Deletes the user, with its tokens through the cascade, in a transaction that stays open until
   * the returned handle releases it.
   */
  private HeldDelete holdDelete(UUID userId) {
    CountDownLatch deleted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);
    CompletableFuture<Integer> rows =
        CompletableFuture.supplyAsync(() ->
            inTenant(() ->
                transactions.execute(status -> {
                  int count =
                      JdbcClient.create(dataSource)
                          .sql("delete from users where id = ?")
                          .param(userId)
                          .update();
                  deleted.countDown();
                  awaitLatch(commit);
                  return count;
                })));
    awaitLatch(deleted);
    return new HeldDelete(rows, commit);
  }

  /** The held delete, committed once another session waits on the deleted user's row lock. */
  private final class HeldDelete implements AutoCloseable {

    private final CompletableFuture<Integer> rows;
    private final CountDownLatch commit;

    HeldDelete(CompletableFuture<Integer> rows, CountDownLatch commit) {
      this.rows = rows;
      this.commit = commit;
    }

    /**
     * Waits until a session of this database waits on a row lock of {@code users}, then commits the
     * delete. Lock waits are matched by relation, not by SQL text, so a change of lock clause or
     * query shape does not matter.
     */
    void releaseOnceTheUserLockIsAwaited() {
      try {
        await().atMost(WAIT).until(() -> sessionsWaitingOnUsers() > 0);
      } finally {
        commit.countDown();
      }
    }

    int rows() throws Exception {
      return rows.get(WAIT.toSeconds(), TimeUnit.SECONDS);
    }

    // Released even when a step fails, so the delete never keeps its locks and connection.
    @Override
    public void close() {
      commit.countDown();
    }
  }

  /**
   * Counts sessions of this database that wait on a lock of a {@code users} row, rather than on a
   * reset token: a tuple lock on {@code users}, or the deleting transaction itself once the waiter
   * holds the tuple lock.
   */
  private int sessionsWaitingOnUsers() {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select count(*) from pg_locks waiting
            join pg_stat_activity session on session.pid = waiting.pid
            where not waiting.granted
              and session.datname = current_database()
              and (waiting.relation = 'users'::regclass
                or (waiting.locktype = 'transactionid' and exists (
                  select 1 from pg_locks held
                  where held.pid = waiting.pid and held.granted
                    and held.locktype = 'tuple' and held.relation = 'users'::regclass)))
            """)
        .query(Integer.class)
        .single();
  }

  private <T> T inTenant(Supplier<T> work) {
    try (TenantContext.Scope scope = TenantContext.open(tenant.getId())) {
      return work.get();
    }
  }

  private static void awaitLatch(CountDownLatch latch) {
    try {
      assertThat(latch.await(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }
}

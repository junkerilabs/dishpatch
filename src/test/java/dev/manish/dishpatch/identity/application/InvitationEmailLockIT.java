package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.identity.InvitationMail;
import dev.manish.dishpatch.identity.domain.PasswordResetToken;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * An invitation email that runs while the invitation is revoked waits for the revoke instead of
 * deadlocking with it: both take the user's row before its tokens.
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
  @Autowired private InvitationProperties invitations;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;

  @Test
  void issueInvitation_whileTheUserIsBeingDeleted_waitsAndSendsNothing() throws Exception {
    Tenant tenant =
        tenants.save(new Tenant("invite-lock-%s".formatted(UUID.randomUUID()), "Invite lock"));
    UUID userId = invitedStaff(tenant);
    CountDownLatch deleted = new CountDownLatch(1);
    CountDownLatch commit = new CountDownLatch(1);

    final CompletableFuture<Integer> revoke =
        CompletableFuture.supplyAsync(() ->
            inTenant(
                tenant,
                () ->
                    transactions.execute(status -> {
                      int rows =
                          JdbcClient.create(dataSource)
                              .sql("delete from users where id = ?")
                              .param(userId)
                              .update();
                      deleted.countDown();
                      awaitLatch(commit);
                      return rows;
                    })));
    awaitLatch(deleted);
    final CompletableFuture<Optional<InvitationMail>> email =
        CompletableFuture.supplyAsync(
            () -> inTenant(tenant, () -> emails.issueInvitation(userId, invitations)));
    try {
      await().atMost(WAIT).until(() -> emailsWaitingOnTheUserLock() > 0);
    } finally {
      // Released even when the wait fails, so the delete never keeps its locks and connection.
      commit.countDown();
    }

    assertThat(revoke.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isEqualTo(1);
    assertThat(email.get(WAIT.toSeconds(), TimeUnit.SECONDS)).isEmpty();
  }

  private UUID invitedStaff(Tenant tenant) {
    return inTenant(
        tenant,
        () ->
            transactions.execute(status -> {
              User user = new User(TestData.email(), "{noop}x", TestData.fullName(), Role.STAFF);
              user.markInvited(Instant.now());
              UUID id = users.save(user).getId();
              tokens.save(
                  new PasswordResetToken(
                      id, TestData.hex(64), Instant.now().plus(Duration.ofDays(1))));
              return id;
            }));
  }

  /**
   * Counts sessions blocked on the user row lock the invitation email takes, so the delete is only
   * released once the email is really waiting behind it.
   */
  private int emailsWaitingOnTheUserLock() {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select count(*) from pg_stat_activity
            where wait_event_type = 'Lock' and query like ? and query like ?
            """)
        .param("%from users%")
        .param("%for no key update%")
        .query(Integer.class)
        .single();
  }

  private static <T> T inTenant(Tenant tenant, Supplier<T> work) {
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

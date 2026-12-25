package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.identity.domain.EmailChange;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.EmailChangeRepository;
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
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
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
 * Two requests take one email address at the same moment (KAN-277). The first one's row is written
 * but not committed when the second checks the address, so only the unique constraint can stop it.
 * The second gets the same answer as when the address was taken long ago, not a 500.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
// The scope variables are only closed, never read, which javac's "try" lint reports.
@SuppressWarnings("try")
class TakenEmailRaceIT {

  private static final Duration WAIT = Duration.ofSeconds(10);

  @Autowired private TenantRepository tenants;
  @Autowired private UserRepository users;
  @Autowired private EmailChangeRepository changes;
  @Autowired private SignInService signIns;
  @Autowired private EmailChanges emailChanges;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;

  private final String email = TestData.email();
  private JdbcClient jdbc;
  private Tenant tenant;

  @BeforeEach
  void createTenant() {
    jdbc = JdbcClient.create(dataSource);
    tenant = tenants.save(new Tenant("race-%s".formatted(UUID.randomUUID()), "Races"));
  }

  @Test
  void register_losingTheRace_answersLikeTakenAddress_andTellsTheOwner() {
    CompletableFuture<Void> second =
        whileTheAddressIsBeingTaken(
            () -> signIns.register(email, TestData.password(), TestData.fullName()));

    assertThat(second).succeedsWithin(WAIT);
    UUID winner =
        jdbc.sql("select id from users where tenant_id = ? and email = ?")
            .params(tenant.getId(), email)
            .query(UUID.class)
            .single();
    assertThat(
            jdbc.sql("select action from audit_events where tenant_id = ? and target_id = ?")
                .params(tenant.getId(), winner.toString())
                .query(String.class)
                .list())
        .contains("DUPLICATE_SIGN_UP");
  }

  @Test
  void confirmEmailChange_losingTheRace_isRefusedLikeTakenAddress() {
    String token = OpaqueTokens.generate();
    String oldEmail = TestData.email();
    UUID userId =
        inTenant(() ->
            transactions.execute(status -> {
              User user = users.save(customer(oldEmail));
              EmailChange change =
                  new EmailChange(
                      user.getId(), oldEmail, email, Instant.now().plus(Duration.ofHours(1)));
              change.issueToken(OpaqueTokens.hash(token));
              changes.save(change);
              return user.getId();
            }));

    CompletableFuture<Void> second = whileTheAddressIsBeingTaken(() -> emailChanges.confirm(token));

    assertThat(second)
        .failsWithin(WAIT)
        .withThrowableOfType(ExecutionException.class)
        .havingCause()
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(IdentityErrorCode.INVALID_EMAIL_CHANGE_TOKEN));
    assertThat(
            jdbc.sql("select email from users where id = ?")
                .param(userId)
                .query(String.class)
                .single())
        .isEqualTo(oldEmail);
  }

  /** Starts the work while another account's row for the address waits to be committed. */
  private CompletableFuture<Void> whileTheAddressIsBeingTaken(Runnable work) {
    return inTenant(() ->
        transactions.execute(status -> {
          users.saveAndFlush(customer(email));
          CompletableFuture<Void> second =
              CompletableFuture.runAsync(() ->
                  inTenant(() -> {
                    work.run();
                    return null;
                  }));
          await().atMost(WAIT).until(() -> second.isDone() || sessionsWaitingForCommit() > 0);
          return second;
        }));
  }

  /** Sessions of this database that wait for another transaction to end. */
  private int sessionsWaitingForCommit() {
    return jdbc.sql(
            """
            select count(*) from pg_locks waiting
            join pg_stat_activity session on session.pid = waiting.pid
            where not waiting.granted and waiting.locktype = 'transactionid'
              and session.datname = current_database()
            """)
        .query(Integer.class)
        .single();
  }

  private static User customer(String address) {
    return new User(address, "{noop}x", TestData.fullName(), Role.CUSTOMER);
  }

  private <T> T inTenant(Supplier<T> work) {
    try (TenantContext.Scope scope = TenantContext.open(tenant.getId())) {
      return work.get();
    }
  }
}

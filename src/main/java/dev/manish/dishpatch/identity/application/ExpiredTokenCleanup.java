package dev.manish.dishpatch.identity.application;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.identity.infrastructure.ExpiredTokenRows;
import java.time.Instant;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Removes refresh tokens, password reset tokens and email change requests that have expired, once a
 * night. An expired token is refused anyway, so keeping its row only grows the tables.
 *
 * <p>The delete runs across tenants, with no tenant bound, so it goes through plain SQL rather than
 * the tenant-filtered token repositories.
 */
@Configuration(proxyBeanMethods = false)
public class ExpiredTokenCleanup {

  /** The task's name in {@code scheduled_tasks}. */
  public static final String TASK_NAME = "identity-expired-token-cleanup";

  private static final Logger LOG = LoggerFactory.getLogger(ExpiredTokenCleanup.class);

  /**
   * The nightly task, at 03:00 UTC when traffic is lowest. db-scheduler runs it on one instance.
   *
   * @param tokens removes the rows
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> expiredTokenCleanupTask(ExpiredTokens tokens) {
    return Tasks.recurring(TASK_NAME, Schedules.cron("0 0 3 * * *", ZoneOffset.UTC))
        .execute((instance, context) -> tokens.removeExpiredBefore(Instant.now()));
  }

  /**
   * The removal itself, kept apart from the schedule so it can be tested directly.
   *
   * @param rows deletes the rows in every tenant
   * @param transactions runs the deletes in one transaction
   * @return the removal
   */
  @Bean
  ExpiredTokens expiredTokens(ExpiredTokenRows rows, TransactionTemplate transactions) {
    return cutoff ->
        transactions.execute(status -> {
          int refresh = rows.deleteRefreshTokensExpiredBefore(cutoff);
          int reset = rows.deleteResetTokensExpiredBefore(cutoff);
          int emailChanges = rows.deleteEmailChangesExpiredBefore(cutoff);
          int operatorRefresh = rows.deleteOperatorRefreshTokensExpiredBefore(cutoff);
          int passwordSteps = rows.deleteOperatorPasswordStepsExpiredBefore(cutoff);
          int resetRequests = rows.deleteResetEmailRequestsBefore(cutoff);
          int ceremonies = rows.deletePasskeyCeremoniesExpiredBefore(cutoff);
          int pairingCodes = rows.deleteDevicePairingCodesExpiredBefore(cutoff);
          LOG.info(
              """
              Removed {} expired refresh tokens, {} reset tokens, {} email changes, {} operator \
              refresh tokens, {} operator password steps, {} reset email requests, {} passkey \
              attempts and {} device pairing codes\
              """,
              refresh,
              reset,
              emailChanges,
              operatorRefresh,
              passwordSteps,
              resetRequests,
              ceremonies,
              pairingCodes);
          return refresh
              + reset
              + emailChanges
              + operatorRefresh
              + passwordSteps
              + resetRequests
              + ceremonies
              + pairingCodes;
        });
  }

  /** Removes expired token rows. */
  @FunctionalInterface
  public interface ExpiredTokens {

    /**
     * Removes every refresh token, password reset token and email change that expired before the
     * cutoff.
     *
     * @param cutoff tokens that expired before this time are removed
     * @return the number of rows removed
     */
    Integer removeExpiredBefore(Instant cutoff);
  }
}

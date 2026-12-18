package dev.manish.dishpatch.identity.application;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.identity.infrastructure.PasswordResetTokenRepository;
import dev.manish.dishpatch.identity.infrastructure.RefreshTokenRepository;
import java.time.Instant;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Removes refresh and password reset tokens that have expired, once a night. An expired token is
 * refused anyway, so keeping its row only grows the tables.
 *
 * <p>The delete runs across tenants. When automatic tenant filtering arrives (KAN-51), this job
 * must run without a tenant filter.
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
   * @param refreshTokens the refresh token table
   * @param resetTokens the password reset token table
   * @param transactions runs both deletes in one transaction
   * @return the removal
   */
  @Bean
  ExpiredTokens expiredTokens(
      RefreshTokenRepository refreshTokens,
      PasswordResetTokenRepository resetTokens,
      TransactionTemplate transactions) {
    return cutoff ->
        transactions.execute(status -> {
          int refresh = refreshTokens.deleteExpiredBefore(cutoff);
          int reset = resetTokens.deleteExpiredBefore(cutoff);
          LOG.info("Removed {} expired refresh tokens and {} reset tokens", refresh, reset);
          return refresh + reset;
        });
  }

  /** Removes expired token rows. */
  @FunctionalInterface
  public interface ExpiredTokens {

    /**
     * Removes every refresh and password reset token that expired before the cutoff.
     *
     * @param cutoff tokens that expired before this time are removed
     * @return the number of rows removed
     */
    Integer removeExpiredBefore(Instant cutoff);
  }
}

package dev.manish.dishpatch.identity.application;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.identity.infrastructure.UnverifiedAccountRows;
import java.time.Clock;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Removes customer accounts whose owner never confirmed the email, once a night (KAN-241). Anyone
 * can sign up with an address they do not own; removing the account after {@link
 * EmailVerificationProperties#unverifiedAccountLifetime()} frees the address for its real owner and
 * keeps such accounts from piling up.
 */
@Configuration(proxyBeanMethods = false)
public class UnverifiedAccountCleanup {

  /** The task's name in {@code scheduled_tasks}. */
  public static final String TASK_NAME = "identity-unverified-account-cleanup";

  private static final Logger LOG = LoggerFactory.getLogger(UnverifiedAccountCleanup.class);

  /**
   * The nightly task, at 03:30 UTC, after the expired token cleanup. db-scheduler runs it on one
   * instance.
   *
   * @param rows deletes the accounts
   * @param properties how long an unconfirmed account is kept
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> unverifiedAccountCleanupTask(
      UnverifiedAccountRows rows, EmailVerificationProperties properties) {
    Clock clock = Clock.systemUTC();
    return Tasks.recurring(TASK_NAME, Schedules.cron("0 30 3 * * *", ZoneOffset.UTC))
        .execute((instance, context) -> {
          int removed =
              rows.deleteUnverifiedCustomersCreatedBefore(
                  clock.instant().minus(properties.unverifiedAccountLifetime()));
          LOG.info("Removed {} unconfirmed customer accounts", removed);
        });
  }
}

package dev.manish.dishpatch.identity.application;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Moves operators' stored authenticator secrets to the primary encryption key once a night, so that
 * after a key rotation the old key can be removed from the key set
 * (docs/operations/secret-encryption.md). A night with no rotation changes no rows.
 */
@Configuration(proxyBeanMethods = false)
public class OperatorTotpKeyRotation {

  /** The task's name in {@code scheduled_tasks}. */
  public static final String TASK_NAME = "identity-operator-totp-key-rotation";

  private static final Logger LOG = LoggerFactory.getLogger(OperatorTotpKeyRotation.class);

  /**
   * The nightly task, at 03:40 UTC, after the SMTP passwords. db-scheduler runs it on one instance.
   *
   * @param authenticators moves the secrets
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> operatorTotpKeyRotationTask(OperatorAuthenticators authenticators) {
    return Tasks.recurring(TASK_NAME, Schedules.cron("0 40 3 * * *", ZoneOffset.UTC))
        .execute((instance, context) ->
            LOG.info(
                "Moved {} operator authenticator secrets to the primary encryption key",
                authenticators.moveAllToPrimaryKey()));
  }
}

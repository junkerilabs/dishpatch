package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.shared.jobs.TenantJobs;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Moves restaurants' stored SMTP passwords to the primary encryption key once a night, so that
 * after a key rotation the old key can be removed from the key set
 * (docs/operations/secret-encryption.md). A password already on the primary key is left as it is,
 * so a night with no rotation changes no rows.
 */
@Configuration(proxyBeanMethods = false)
public class MailPasswordKeyRotation {

  /** The task's name in {@code scheduled_tasks}. */
  public static final String TASK_NAME = "notification-mail-password-key-rotation";

  private static final Logger LOG = LoggerFactory.getLogger(MailPasswordKeyRotation.class);

  /**
   * The nightly task, at 03:30 UTC. db-scheduler runs it on one instance.
   *
   * @param rotation moves the passwords
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> mailPasswordKeyRotationTask(MailPasswordRotation rotation) {
    return Tasks.recurring(TASK_NAME, Schedules.cron("0 30 3 * * *", ZoneOffset.UTC))
        .execute((instance, context) -> rotation.moveAllToPrimaryKey());
  }

  /**
   * The work itself, kept apart from the schedule so it can be tested directly.
   *
   * @param tenants runs the work once per active tenant; suspended tenants are skipped
   *     (docs/operations/secret-encryption.md)
   * @param settings moves one tenant's password
   * @return the rotation
   */
  @Bean
  MailPasswordRotation mailPasswordRotation(
      TenantJobs tenants, TenantMailSettingsService settings) {
    return () -> {
      AtomicInteger moved = new AtomicInteger();
      TenantJobs.Summary summary =
          tenants.forEachActiveTenant(
              TASK_NAME,
              tenantId -> {
                if (settings.moveToPrimaryKey()) {
                  moved.incrementAndGet();
                }
              });
      LOG.info("Moved {} SMTP passwords to the primary encryption key", moved.get());
      if (summary.failed() > 0) {
        // A failed run shows in scheduled_tasks, so nobody removes the old key while some
        // passwords still need it.
        throw new IllegalStateException(
            summary.failed() + " tenants' SMTP passwords could not be moved; keep the old key");
      }
      return moved.get();
    };
  }

  /** Moves every tenant's SMTP password to the primary key. */
  @FunctionalInterface
  public interface MailPasswordRotation {

    /**
     * Encrypts again every stored password that an older key encrypted.
     *
     * @return how many passwords were encrypted again
     */
    int moveAllToPrimaryKey();
  }
}

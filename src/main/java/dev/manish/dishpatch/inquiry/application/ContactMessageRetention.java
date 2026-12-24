package dev.manish.dishpatch.inquiry.application;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Deletes guests' messages once they are old (KAN-314), once a night, because the contact page
 * promises that a guest's details are used only to reply. The delete spans every tenant and runs
 * with no tenant bound, in bounded batches.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ContactMessageRetentionProperties.class)
public class ContactMessageRetention {

  /** The task's name in {@code scheduled_tasks}. */
  public static final String TASK_NAME = "contact-message-retention";

  /** Rows deleted per statement, so one run never holds a long lock. */
  static final int BATCH_SIZE = 1000;

  /** Batches per run; the next night continues where this one stopped. */
  static final int MAX_BATCHES = 100;

  private static final Logger LOG = LoggerFactory.getLogger(ContactMessageRetention.class);

  /**
   * The nightly task, at 04:00 UTC, after the other cleanups.
   *
   * @param jdbc runs the delete across tenants
   * @param properties how long messages are kept
   * @param clock the current time
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> contactMessageRetentionTask(
      TenantJdbc jdbc, ContactMessageRetentionProperties properties, Clock clock) {
    return Tasks.recurring(TASK_NAME, Schedules.cron("0 0 4 * * *", ZoneOffset.UTC))
        .execute((instance, context) -> deleteOld(jdbc, properties, clock));
  }

  /**
   * Deletes the messages received before the retention cutoff.
   *
   * @param jdbc runs the delete across tenants
   * @param properties how long messages are kept
   * @param clock the current time
   * @return how many messages were deleted
   */
  static int deleteOld(TenantJdbc jdbc, ContactMessageRetentionProperties properties, Clock clock) {
    OffsetDateTime cutoff =
        OffsetDateTime.ofInstant(clock.instant().minus(properties.retention()), ZoneOffset.UTC);
    int total = 0;
    for (int batch = 0; batch < MAX_BATCHES; batch++) {
      int deleted =
          jdbc.acrossTenants(
                  """
                  DELETE FROM contact_messages
                  WHERE id IN (
                    SELECT id FROM contact_messages
                    WHERE received_at < :cutoff
                    ORDER BY received_at
                    FETCH FIRST (:batchSize) ROWS ONLY)
                  """)
              .param("cutoff", cutoff)
              .param("batchSize", BATCH_SIZE)
              .update();
      total += deleted;
      if (deleted < BATCH_SIZE) {
        break;
      }
    }
    LOG.atInfo().setMessage("Deleted old contact messages").addKeyValue("items", total).log();
    return total;
  }
}

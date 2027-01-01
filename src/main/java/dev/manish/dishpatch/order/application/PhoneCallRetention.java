package dev.manish.dishpatch.order.application;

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
 * Deletes calls once they are old, once a night: who called is only useful for a while. The delete
 * spans every tenant and runs with no tenant bound, in bounded batches.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PhoneCallRetentionProperties.class)
public class PhoneCallRetention {

  /** The task's name in {@code scheduled_tasks}. */
  public static final String TASK_NAME = "phone-call-retention";

  /** Rows deleted per statement, so one run never holds a long lock. */
  static final int BATCH_SIZE = 1000;

  /** Batches per run; the next night continues where this one stopped. */
  static final int MAX_BATCHES = 100;

  private static final Logger LOG = LoggerFactory.getLogger(PhoneCallRetention.class);

  /**
   * The nightly task, at 04:10 UTC, after the other cleanups.
   *
   * @param jdbc runs the delete across tenants
   * @param properties how long calls are kept
   * @param clock the current time
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> phoneCallRetentionTask(
      TenantJdbc jdbc, PhoneCallRetentionProperties properties, Clock clock) {
    return Tasks.recurring(TASK_NAME, Schedules.cron("0 10 4 * * *", ZoneOffset.UTC))
        .execute((instance, context) -> deleteOld(jdbc, properties, clock));
  }

  /**
   * Deletes the calls from before the retention cutoff.
   *
   * @param jdbc runs the delete across tenants
   * @param properties how long calls are kept
   * @param clock the current time
   * @return how many calls were deleted
   */
  static int deleteOld(TenantJdbc jdbc, PhoneCallRetentionProperties properties, Clock clock) {
    OffsetDateTime cutoff =
        OffsetDateTime.ofInstant(clock.instant().minus(properties.retention()), ZoneOffset.UTC);
    int total = 0;
    for (int batch = 0; batch < MAX_BATCHES; batch++) {
      int deleted =
          jdbc.acrossTenants(
                  """
                  DELETE FROM phone_calls
                  WHERE id IN (
                    SELECT id FROM phone_calls
                    WHERE started_at < :cutoff
                    ORDER BY started_at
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
    LOG.atInfo().setMessage("Deleted old phone calls").addKeyValue("items", total).log();
    return total;
  }
}

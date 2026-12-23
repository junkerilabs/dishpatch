package dev.manish.dishpatch.payment.application;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.Types;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.SqlParameterValue;

/**
 * Empties the stored payload of Stripe events that finished long ago (KAN-260), once a night.
 * Payloads are already redacted to handler fields when stored; this bounds even those. The event
 * row stays, so what arrived and how it ended remains reconcilable. The update spans every tenant
 * and runs with no tenant bound, in bounded batches.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StripeEventRetentionProperties.class)
public class StripeEventRetention {

  /** The task's name in {@code scheduled_tasks}. */
  public static final String TASK_NAME = "stripe-event-retention";

  /** Rows emptied per statement, so one run never holds a long lock. */
  static final int BATCH_SIZE = 1000;

  /** Batches per run; the next night continues where this one stopped. */
  static final int MAX_BATCHES = 100;

  private static final Logger LOG = LoggerFactory.getLogger(StripeEventRetention.class);

  /**
   * The nightly task, at 03:45 UTC, after the other cleanups.
   *
   * @param jdbc runs the update across tenants
   * @param properties how long payloads are kept
   * @param clock the current time
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> stripeEventRetentionTask(
      TenantJdbc jdbc, StripeEventRetentionProperties properties, Clock clock) {
    return Tasks.recurring(TASK_NAME, Schedules.cron("0 45 3 * * *", ZoneOffset.UTC))
        .execute((instance, context) -> expire(jdbc, properties, clock));
  }

  /**
   * Empties payloads of events finished before the retention cutoff.
   *
   * @param jdbc runs the update across tenants
   * @param properties how long payloads are kept
   * @param clock the current time
   * @return how many payloads were emptied
   */
  static int expire(TenantJdbc jdbc, StripeEventRetentionProperties properties, Clock clock) {
    OffsetDateTime cutoff =
        OffsetDateTime.ofInstant(clock.instant().minus(properties.retention()), ZoneOffset.UTC);
    int total = 0;
    for (int batch = 0; batch < MAX_BATCHES; batch++) {
      // The empty-payload test is a literal, matching the partial index (V535), so the planner
      // skips events already emptied.
      int emptied =
          jdbc.acrossTenants(
                  """
                  UPDATE integration_events SET payload = :empty
                  WHERE id IN (
                    SELECT id FROM integration_events
                    WHERE processed_at < :cutoff AND payload <> CAST('{}' AS jsonb)
                    ORDER BY processed_at
                    FETCH FIRST (:batchSize) ROWS ONLY)
                  """)
              .param("empty", new SqlParameterValue(Types.OTHER, "{}"))
              .param("cutoff", cutoff)
              .param("batchSize", BATCH_SIZE)
              .update();
      total += emptied;
      if (emptied < BATCH_SIZE) {
        break;
      }
    }
    LOG.atInfo()
        .setMessage("Emptied expired Stripe event payloads")
        .addKeyValue("items", total)
        .log();
    return total;
  }
}

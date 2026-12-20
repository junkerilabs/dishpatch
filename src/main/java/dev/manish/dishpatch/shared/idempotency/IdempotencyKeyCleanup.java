package dev.manish.dishpatch.shared.idempotency;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Removes expired idempotency keys once a night. An expired key is already ignored, so keeping its
 * row only grows the table. The delete spans every tenant, so it runs with no tenant bound.
 */
@Configuration(proxyBeanMethods = false)
public class IdempotencyKeyCleanup {

  /** The task's name in {@code scheduled_tasks}. */
  public static final String TASK_NAME = "idempotency-key-cleanup";

  private static final Logger LOG = LoggerFactory.getLogger(IdempotencyKeyCleanup.class);

  /**
   * The nightly task, at 03:15 UTC, after the token cleanup. db-scheduler runs it on one instance.
   *
   * @param keys removes the rows
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> idempotencyKeyCleanupTask(ExpiredIdempotencyKeys keys) {
    return Tasks.recurring(TASK_NAME, Schedules.cron("0 15 3 * * *", ZoneOffset.UTC))
        .execute((instance, context) -> keys.remove());
  }

  /**
   * The removal itself, kept apart from the schedule so it can be tested directly.
   *
   * @param jdbc runs the delete across tenants
   * @return the removal
   */
  @Bean
  ExpiredIdempotencyKeys expiredIdempotencyKeys(TenantJdbc jdbc) {
    return () -> {
      int removed =
          jdbc.acrossTenants("DELETE FROM idempotency_keys WHERE expires_at <= now()").update();
      LOG.info("Removed {} expired idempotency keys", removed);
      return removed;
    };
  }

  /** Removes expired idempotency keys. */
  @FunctionalInterface
  public interface ExpiredIdempotencyKeys {

    /**
     * Removes every idempotency key that has expired.
     *
     * @return the number of keys removed
     */
    int remove();
  }
}

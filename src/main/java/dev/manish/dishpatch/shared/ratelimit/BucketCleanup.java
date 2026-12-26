package dev.manish.dishpatch.shared.ratelimit;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Removes the rows of buckets that are full again, so the table holds only limits in use. */
@Configuration(proxyBeanMethods = false)
class BucketCleanup {

  /** The task's name in {@code scheduled_tasks}. */
  static final String TASK_NAME = "rate-limit-bucket-cleanup";

  private static final Logger LOG = LoggerFactory.getLogger(BucketCleanup.class);

  /**
   * The hourly task. With request limits in the database a row lives a minute or more per caller,
   * so once a night would let them pile up. db-scheduler runs it on one instance.
   *
   * @param buckets removes the rows
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> rateLimitBucketCleanupTask(DatabaseBuckets buckets) {
    return Tasks.recurring(TASK_NAME, Schedules.fixedDelay(Duration.ofHours(1)))
        .execute((instance, context) ->
            LOG.info("Removed {} rate limit buckets that are full again", buckets.removeExpired()));
  }
}

package dev.manish.dishpatch.location.application;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.location.infrastructure.ExpiredGeocodeRows;
import dev.manish.dishpatch.location.infrastructure.MapsProperties;
import java.time.Instant;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Deletes stored geocoding answers once they are older than Google's terms allow, once a night. A
 * lookup already ignores an old answer; the delete makes sure it is not kept.
 */
@Configuration(proxyBeanMethods = false)
public class GeocodeCleanup {

  /** The task's name in {@code scheduled_tasks}. */
  public static final String TASK_NAME = "location-geocode-cleanup";

  private static final Logger LOG = LoggerFactory.getLogger(GeocodeCleanup.class);

  /**
   * The nightly task, at 03:30 UTC, after the token cleanup. db-scheduler runs it on one instance.
   *
   * @param expired removes the rows
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> geocodeCleanupTask(ExpiredGeocodes expired) {
    return Tasks.recurring(TASK_NAME, Schedules.cron("0 30 3 * * *", ZoneOffset.UTC))
        .execute((instance, context) -> expired.removeOlderThanLifetime(Instant.now()));
  }

  /**
   * The removal itself, kept apart from the schedule so it can be tested directly.
   *
   * @param rows deletes the rows in every tenant
   * @param properties how long an answer may be kept
   * @return the removal
   */
  @Bean
  ExpiredGeocodes expiredGeocodes(ExpiredGeocodeRows rows, MapsProperties properties) {
    return now -> {
      int removed = rows.deleteGeocodedBefore(now.minus(properties.storedAnswerLifetime()));
      LOG.info("Removed {} expired geocoding answers", removed);
      return removed;
    };
  }

  /** Removes stored geocoding answers that are too old to keep. */
  @FunctionalInterface
  public interface ExpiredGeocodes {

    /**
     * Removes every answer older than the stored-answer lifetime.
     *
     * @param now the current time
     * @return the number of rows removed
     */
    Integer removeOlderThanLifetime(Instant now);
  }
}

package dev.manish.dishpatch.location.application;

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
 * Moves the stored secrets of locations' integrations to the primary encryption key once a night,
 * so that after a key rotation the old key can be removed (docs/operations/secret-encryption.md). A
 * night with no rotation changes no rows.
 */
@Configuration(proxyBeanMethods = false)
public class IntegrationKeyRotation {

  /** The task's name in {@code scheduled_tasks}. */
  public static final String TASK_NAME = "location-integration-key-rotation";

  private static final Logger LOG = LoggerFactory.getLogger(IntegrationKeyRotation.class);

  /**
   * The nightly task, at 03:35 UTC. db-scheduler runs it on one instance.
   *
   * @param tenants runs the work once per active tenant
   * @param settings moves one tenant's secrets
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> integrationKeyRotationTask(TenantJobs tenants, IntegrationSettings settings) {
    return Tasks.recurring(TASK_NAME, Schedules.cron("0 35 3 * * *", ZoneOffset.UTC))
        .execute((instance, context) -> moveAll(tenants, settings));
  }

  /**
   * Moves every active tenant's secrets.
   *
   * @param tenants runs the work once per active tenant
   * @param settings moves one tenant's secrets
   * @throws IllegalStateException when a tenant's secrets could not be moved, so the failed run
   *     shows and nobody removes the old key
   */
  static void moveAll(TenantJobs tenants, IntegrationSettings settings) {
    AtomicInteger moved = new AtomicInteger();
    TenantJobs.Summary summary =
        tenants.forEachActiveTenant(
            TASK_NAME, tenantId -> moved.addAndGet(settings.moveToPrimaryKey()));
    LOG.info("Moved {} locations' integration secrets to the primary encryption key", moved.get());
    if (summary.failed() > 0) {
      throw new IllegalStateException(
          "%d tenants' integration secrets could not be moved; keep the old key"
              .formatted(summary.failed()));
    }
  }
}

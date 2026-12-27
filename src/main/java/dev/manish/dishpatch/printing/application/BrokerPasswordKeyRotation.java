package dev.manish.dishpatch.printing.application;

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
 * Moves the passwords of locations' own printer brokers to the primary encryption key once a night,
 * so that after a key rotation the old key can be removed (docs/operations/secret-encryption.md). A
 * night with no rotation changes no rows.
 */
@Configuration(proxyBeanMethods = false)
public class BrokerPasswordKeyRotation {

  /** The task's name in {@code scheduled_tasks}. */
  public static final String TASK_NAME = "printing-broker-password-key-rotation";

  private static final Logger LOG = LoggerFactory.getLogger(BrokerPasswordKeyRotation.class);

  /**
   * The nightly task, at 03:50 UTC. db-scheduler runs it on one instance.
   *
   * @param tenants runs the work once per active tenant
   * @param brokers moves one tenant's passwords
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> brokerPasswordKeyRotationTask(TenantJobs tenants, OwnBrokers brokers) {
    return Tasks.recurring(TASK_NAME, Schedules.cron("0 50 3 * * *", ZoneOffset.UTC))
        .execute((instance, context) -> moveAll(tenants, brokers));
  }

  /**
   * Moves every active tenant's broker passwords.
   *
   * @param tenants runs the work once per active tenant
   * @param brokers moves one tenant's passwords
   * @throws IllegalStateException when a tenant's passwords could not be moved, so the failed run
   *     shows and nobody removes the old key
   */
  static void moveAll(TenantJobs tenants, OwnBrokers brokers) {
    AtomicInteger moved = new AtomicInteger();
    TenantJobs.Summary summary =
        tenants.forEachActiveTenant(
            TASK_NAME, tenantId -> moved.addAndGet(brokers.moveToPrimaryKey()));
    LOG.info("Moved {} printer broker passwords to the primary encryption key", moved.get());
    if (summary.failed() > 0) {
      throw new IllegalStateException(
          "%d tenants' printer broker passwords could not be moved; keep the old key"
              .formatted(summary.failed()));
    }
  }
}

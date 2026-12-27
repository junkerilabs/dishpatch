package dev.manish.dishpatch.platform.application;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.platform.infrastructure.ArchivedRecordRows;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.function.IntUnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Archives records older than their period, once a night (KAN-188). No period is set by default, so
 * by default it moves nothing.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RecordArchiveProperties.class)
public class RecordArchive {

  /** The task's name in {@code scheduled_tasks}. */
  public static final String TASK_NAME = "record-archive";

  /** Records moved per statement, so one run never holds a long lock. */
  static final int BATCH_SIZE = 500;

  /** Batches of each kind per run; the next night continues where this one stopped. */
  static final int MAX_BATCHES = 100;

  private static final Logger LOG = LoggerFactory.getLogger(RecordArchive.class);

  /**
   * The nightly task, at 04:30 UTC, after the cleanups.
   *
   * @param rows moves the records
   * @param properties how long each kind stays
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> recordArchiveTask(
      ArchivedRecordRows rows, RecordArchiveProperties properties) {
    return Tasks.recurring(TASK_NAME, Schedules.cron("0 30 4 * * *", ZoneOffset.UTC))
        .execute((instance, context) -> archive(rows, properties));
  }

  /**
   * Archives what is older than its period.
   *
   * @param rows moves the records
   * @param properties how long each kind stays
   */
  static void archive(ArchivedRecordRows rows, RecordArchiveProperties properties) {
    Period orders = properties.ordersAfter();
    if (orders != null) {
      run("orders", batch -> rows.archiveOrders(orders, batch, properties.anonymizeOrders()));
    }
    Period auditEvents = properties.auditEventsAfter();
    if (auditEvents != null) {
      run("audit events", batch -> rows.archiveAuditEvents(auditEvents, batch));
    }
    Period integrationEvents = properties.integrationEventsAfter();
    if (integrationEvents != null) {
      run("integration events", batch -> rows.archiveIntegrationEvents(integrationEvents, batch));
    }
  }

  private static void run(String kind, IntUnaryOperator archiveBatch) {
    int total = 0;
    for (int batch = 0; batch < MAX_BATCHES; batch++) {
      int archived = archiveBatch.applyAsInt(BATCH_SIZE);
      total += archived;
      if (archived < BATCH_SIZE) {
        break;
      }
    }
    LOG.atInfo()
        .setMessage("Archived old records")
        .addKeyValue("kind", kind)
        .addKeyValue("items", total)
        .log();
  }
}

package dev.manish.dishpatch.printing.application;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.printing.infrastructure.BrokerAccounts;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

/**
 * Takes back the broker logins of printers no restaurant has any more, or that only locations
 * printing through their own broker (KAN-210) have (KAN-293). It runs every 20 seconds with no
 * restaurant bound, so with the scheduler polling every 10 a removed printer is signed out within a
 * minute, and a removal the broker missed while it was down is caught up. Logins from {@code
 * MQTT_PRINTER_ACCOUNTS} are not the plugin's and are never touched.
 */
@Component
@ConditionalOnBooleanProperty("dishpatch.printing.enabled")
public class PrinterLoginCleanup {

  /** The task's name in {@code scheduled_tasks}. */
  static final String TASK_NAME = "printer-login-cleanup";

  private static final Logger LOG = LoggerFactory.getLogger(PrinterLoginCleanup.class);

  private final BrokerAccounts accounts;
  private final TenantJdbc jdbc;

  /**
   * Creates the clean-up.
   *
   * @param accounts the broker's accounts
   * @param jdbc finds which printers still exist, across restaurants
   */
  public PrinterLoginCleanup(BrokerAccounts accounts, TenantJdbc jdbc) {
    this.accounts = accounts;
    this.jdbc = jdbc;
  }

  /**
   * Removes every login the plugin manages whose CPU id no printer row has. The names are read
   * before the rows, so a printer added meanwhile keeps the login it gets afterwards.
   *
   * @return how many logins were taken back
   */
  public int removeUnused() {
    Set<String> unused = new HashSet<>(accounts.names());
    if (unused.isEmpty()) {
      return 0;
    }
    unused.removeAll(
        jdbc.acrossTenants(
                """
                select p.cpu_id from printers p where p.cpu_id in (:names)
                  and not exists(select 1 from location_brokers b where b.location_id = p.location_id)
                """)
            .param("names", Set.copyOf(unused))
            .query(String.class)
            .set());
    unused.forEach(accounts::remove);
    return unused.size();
  }

  /**
   * The task. db-scheduler runs it on one instance; a broker that can't be reached fails this run
   * and the next one tries again.
   *
   * @param cleanup this clean-up
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  static RecurringTask<Void> printerLoginCleanupTask(PrinterLoginCleanup cleanup) {
    return Tasks.recurring(TASK_NAME, Schedules.fixedDelay(Duration.ofSeconds(20)))
        .execute((instance, context) -> {
          int removed = cleanup.removeUnused();
          if (removed > 0) {
            LOG.info("Took back the broker logins of {} removed printers", removed);
          }
        });
  }
}

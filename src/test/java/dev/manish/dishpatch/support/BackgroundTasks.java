package dev.manish.dishpatch.support;

import com.github.kagkarlsson.scheduler.Scheduler;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.awaitility.Awaitility;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Ends the background tasks of a test's restaurants before the test removes their rows. Saving an
 * order can schedule tasks, such as the customer's email or adding up a day's sales, which run on
 * their own thread and may add a row between two of the cleanup's deletes.
 */
public final class BackgroundTasks {

  private BackgroundTasks() {}

  /**
   * Drops the tasks not yet picked and waits for the picked ones, whose row goes only once their
   * transaction has committed.
   *
   * @param jdbc a client with no tenant bound
   * @param tenantIds the restaurants whose orders and locations the tasks are for
   */
  public static void finish(JdbcClient jdbc, List<UUID> tenantIds) {
    List<String> owners =
        jdbc.sql(
                """
                select cast(id as varchar(36)) from orders where tenant_id in (:ids)
                union all
                select cast(id as varchar(36)) from locations where tenant_id in (:ids)\
                """)
            .param("ids", tenantIds)
            .query(String.class)
            .list();
    if (owners.isEmpty()) {
      return;
    }
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> {
          // A task instance starts with the id it is for, whose text is 36 characters long.
          jdbc.sql(
                  """
                  delete from scheduled_tasks
                   where not picked and substring(task_instance from 1 for 36) in (:owners)\
                  """)
              .param("owners", owners)
              .update();
          return remaining(jdbc, owners) == 0;
        });
  }

  /**
   * Does something while no background task runs, for a test that counts every statement the
   * application sends. Tasks that come back by themselves, such as the watch over paired programs,
   * would be counted too.
   *
   * @param scheduler runs the tasks
   * @param work what to do meanwhile
   * @param <T> what it answers
   * @return its answer
   * @throws Exception what it throws
   */
  public static <T> T whilePaused(Scheduler scheduler, Callable<T> work) throws Exception {
    scheduler.pause();
    try {
      Awaitility.await()
          .during(Duration.ofMillis(200))
          .atMost(Duration.ofSeconds(30))
          .until(() -> scheduler.getCurrentlyExecuting().isEmpty());
      return work.call();
    } finally {
      scheduler.resume();
    }
  }

  private static long remaining(JdbcClient jdbc, List<String> owners) {
    return jdbc.sql(
            """
            select count(*) from scheduled_tasks
             where substring(task_instance from 1 for 36) in (:owners)\
            """)
        .param("owners", owners)
        .query(Long.class)
        .single();
  }
}

package dev.manish.dishpatch.shared.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.kagkarlsson.scheduler.Scheduler;
import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * Proves a paused test context leaves queued tasks alone and runs them once it is used again, so a
 * cached context never takes tasks another context queued on a shared database.
 */
@SpringBootTest(properties = "db-scheduler.polling-interval=200ms")
@Import({PostgresContainerConfiguration.class, PausedContextSchedulerIT.TestTasks.class})
class PausedContextSchedulerIT {

  private static final TaskDescriptor<Void> WORK = TaskDescriptor.of("test-paused-work");

  @Autowired private ConfigurableApplicationContext context;
  @Autowired private Scheduler scheduler;
  @Autowired private SchedulerClient schedulerClient;
  @Autowired private Set<String> ran;

  @Test
  void pausedContext_runsNoTasks_untilItRestarts() {
    context.pause();
    try {
      assertThat(scheduler.getSchedulerState().isPaused()).isTrue();
      schedulerClient.scheduleIfNotExists(WORK.instance("while-paused").scheduledTo(Instant.now()));

      // Ten polling intervals: an unpaused scheduler would have run the task several times over.
      // The check fails as soon as the task runs, instead of only looking once at the end.
      await().during(Duration.ofSeconds(2)).until(() -> !ran.contains("while-paused"));
    } finally {
      context.restart();
    }

    assertThat(scheduler.getSchedulerState().isPaused()).isFalse();
    await().atMost(Duration.ofSeconds(15)).until(() -> ran.contains("while-paused"));
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class TestTasks {

    @Bean
    Set<String> ran() {
      return ConcurrentHashMap.newKeySet();
    }

    @Bean
    OneTimeTask<Void> pausedWorkTask(Set<String> ran) {
      return Tasks.oneTime(WORK).execute((instance, context) -> ran.add(instance.getId()));
    }
  }
}

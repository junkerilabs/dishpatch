package dev.manish.dishpatch.shared.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest
@Import({PostgresContainerConfiguration.class, JobSchedulerIT.TestTasks.class})
@ExtendWith(OutputCaptureExtension.class)
class JobSchedulerIT {

  private static final TaskDescriptor<Greeting> GREETING =
      TaskDescriptor.of("test-greeting", Greeting.class);

  @Autowired private SchedulerClient schedulerClient;
  @Autowired private CompletableFuture<Run> runs;
  @Autowired private JdbcClient jdbc;
  @Autowired private MeterRegistry meterRegistry;

  @Test
  void oneTimeTask_runsOnVirtualThreadWithJsonData_andIsRecorded(CapturedOutput output)
      throws Exception {
    schedulerClient.scheduleIfNotExists(
        GREETING.instance("greeting-1").data(new Greeting("hello")).scheduledTo(Instant.now()));

    Run run = runs.get(10, TimeUnit.SECONDS);

    assertThat(run.message()).isEqualTo("hello");
    assertThat(run.virtualThread()).isTrue();
    assertThat(run.threadName()).startsWith("job-");
    awaitCompletionCount();
    assertThat(output)
        .contains("Job run finished")
        .contains("test-greeting")
        .contains("greeting-1");
  }

  @Test
  void taskData_isStoredAsJson() {
    schedulerClient.scheduleIfNotExists(
        GREETING
            .instance("greeting-later")
            .data(new Greeting("later"))
            .scheduledTo(Instant.now().plus(Duration.ofDays(1))));

    String stored =
        jdbc.sql(
                "SELECT convert_from(task_data, 'UTF8') FROM scheduled_tasks"
                    + " WHERE task_name = 'test-greeting' AND task_instance = 'greeting-later'")
            .query(String.class)
            .single();

    assertThat(stored).isEqualTo("{\"message\":\"later\"}");
  }

  private void awaitCompletionCount() throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline) {
      var counter =
          meterRegistry
              .find("dbscheduler_task_completions")
              .tag("task", "test-greeting")
              .tag("result", "ok")
              .counter();
      if (counter != null && counter.count() >= 1) {
        return;
      }
      Thread.sleep(50);
    }
    throw new AssertionError("No completion metric for test-greeting");
  }

  record Greeting(String message) {}

  record Run(String message, boolean virtualThread, String threadName) {}

  @TestConfiguration(proxyBeanMethods = false)
  static class TestTasks {

    @Bean
    CompletableFuture<Run> runs() {
      return new CompletableFuture<>();
    }

    @Bean
    OneTimeTask<Greeting> greetingTask(CompletableFuture<Run> runs) {
      return Tasks.oneTime(GREETING)
          .execute((instance, context) ->
              runs.complete(
                  new Run(
                      instance.getData().message(),
                      Thread.currentThread().isVirtual(),
                      Thread.currentThread().getName())));
    }
  }
}

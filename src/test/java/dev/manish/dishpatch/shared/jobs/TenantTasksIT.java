package dev.manish.dishpatch.shared.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
import tools.jackson.databind.json.JsonMapper;

/** Proves tasks for one tenant run inside that tenant, and tasks with no tenant are refused. */
@SpringBootTest(properties = "db-scheduler.polling-interval=200ms")
@Import({PostgresContainerConfiguration.class, TenantTasksIT.TestTasks.class})
@ExtendWith(OutputCaptureExtension.class)
class TenantTasksIT {

  private static final JsonMapper JSON = JsonMapper.shared();

  private static final TaskDescriptor<TenantWork> WORK =
      TaskDescriptor.of("test-tenant-work", TenantWork.class);

  @Autowired private SchedulerClient schedulerClient;
  @Autowired private JdbcClient jdbc;
  @Autowired private Map<String, UUID> boundTenants;

  // The scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  @Test
  void task_scheduledInsideTenant_runsInThatTenant(CapturedOutput output) {
    UUID tenantId = UUID.randomUUID();
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      schedule("bound", new TenantWork(TenantTaskData.currentTenantId()));
    }

    await().atMost(Duration.ofSeconds(15)).until(() -> boundTenants.containsKey("bound"));
    assertThat(boundTenants).containsEntry("bound", tenantId);
    await()
        .atMost(Duration.ofSeconds(15))
        .until(() ->
            output
                .toString()
                .lines()
                .filter(line -> line.startsWith("{"))
                .map(JSON::readTree)
                .anyMatch(log ->
                    "bound".equals(log.path("taskInstance").asString(""))
                        && tenantId.toString().equals(log.path("tenantId").asString(""))));
  }

  @Test
  void task_withoutTenant_isRefusedAndNotRun() {
    schedule("unbound", new TenantWork(null));

    await().atMost(Duration.ofSeconds(15)).until(() -> consecutiveFailures("unbound") == 1);
    assertThat(boundTenants).doesNotContainKey("unbound");
  }

  @Test
  void currentTenantId_outsideTenant_failsBeforeAnythingIsScheduled() {
    assertThatThrownBy(TenantTaskData::currentTenantId).isInstanceOf(IllegalStateException.class);
  }

  private void schedule(String id, TenantWork data) {
    schedulerClient.scheduleIfNotExists(WORK.instance(id).data(data).scheduledTo(Instant.now()));
  }

  private int consecutiveFailures(String id) {
    return jdbc.sql(
            "SELECT consecutive_failures FROM scheduled_tasks"
                + " WHERE task_name = 'test-tenant-work' AND task_instance = :id")
        .param("id", id)
        .query(Integer.class)
        .optional()
        .orElse(0);
  }

  record TenantWork(UUID tenantId) implements TenantTaskData {}

  @TestConfiguration(proxyBeanMethods = false)
  static class TestTasks {

    @Bean
    Map<String, UUID> boundTenants() {
      return new ConcurrentHashMap<>();
    }

    @Bean
    OneTimeTask<TenantWork> tenantWorkTask(Map<String, UUID> boundTenants) {
      return Tasks.oneTime(WORK)
          .onFailure(SideEffectRetries.retryThenKeep())
          .execute(
              (instance, context) -> boundTenants.put(instance.getId(), TenantContext.require()));
    }
  }
}

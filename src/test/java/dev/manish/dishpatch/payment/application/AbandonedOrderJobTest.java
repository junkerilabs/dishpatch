package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.schedule.FixedDelay;
import dev.manish.dishpatch.shared.jobs.TenantJobs;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class AbandonedOrderJobTest {

  private final AbandonedOrderJob job = new AbandonedOrderJob();

  @Test
  void enabled_runsEveryInterval() {
    RecurringTask<Void> task = task(true);

    assertThat(task.getName()).isEqualTo(AbandonedOrderJob.TASK_NAME);
    assertThat(task.getSchedule()).isEqualTo(FixedDelay.of(Duration.ofMinutes(5)));
  }

  @Test
  void disabled_neverRuns() {
    assertThat(task(false).getSchedule().isDisabled()).isTrue();
  }

  private RecurringTask<Void> task(boolean enabled) {
    return job.abandonedOrdersTask(
        mock(TenantJobs.class),
        mock(AbandonedOrderSweep.class),
        new AbandonedOrderProperties(
            Duration.ofHours(12), Duration.ofMinutes(30), 100, Duration.ofMinutes(5), enabled));
  }
}

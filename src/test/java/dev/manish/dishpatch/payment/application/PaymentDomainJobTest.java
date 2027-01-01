package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.schedule.FixedDelay;
import dev.manish.dishpatch.shared.jobs.TenantJobs;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class PaymentDomainJobTest {

  private final PaymentDomainJob job = new PaymentDomainJob();

  @Test
  void enabled_runsEveryInterval() {
    RecurringTask<Void> task = task(true);

    assertThat(task.getName()).isEqualTo(PaymentDomainJob.TASK_NAME);
    assertThat(task.getSchedule()).isEqualTo(FixedDelay.of(Duration.ofHours(1)));
  }

  @Test
  void disabled_neverRuns() {
    assertThat(task(false).getSchedule().isDisabled()).isTrue();
  }

  private RecurringTask<Void> task(boolean enabled) {
    return job.paymentDomainsTask(
        mock(TenantJobs.class),
        mock(PaymentDomainRegistration.class),
        new PaymentDomainProperties(Duration.ofHours(1), enabled));
  }
}

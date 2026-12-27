package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.shared.jobs.TenantJobs;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class BrokerPasswordKeyRotationTest {

  private final TenantJobs tenants = mock();
  private final OwnBrokers brokers = mock();

  @Test
  void moveAll_visitsEveryTenant() {
    given(tenants.forEachActiveTenant(eq(BrokerPasswordKeyRotation.TASK_NAME), any()))
        .willAnswer(call -> {
          Consumer<UUID> work = call.getArgument(1);
          work.accept(UUID.randomUUID());
          work.accept(UUID.randomUUID());
          return new TenantJobs.Summary(2, 0);
        });

    BrokerPasswordKeyRotation.moveAll(tenants, brokers);

    verify(brokers, times(2)).moveToPrimaryKey();
  }

  @Test
  void moveAll_anyTenantFailing_failsTheRun() {
    given(tenants.forEachActiveTenant(eq(BrokerPasswordKeyRotation.TASK_NAME), any()))
        .willReturn(new TenantJobs.Summary(3, 1));

    assertThatIllegalStateException()
        .isThrownBy(() -> BrokerPasswordKeyRotation.moveAll(tenants, brokers))
        .withMessageContaining("1 tenants");
  }

  @Test
  void task_runsUnderItsName() {
    assertThat(
            new BrokerPasswordKeyRotation()
                .brokerPasswordKeyRotationTask(tenants, brokers)
                .getName())
        .isEqualTo(BrokerPasswordKeyRotation.TASK_NAME);
  }
}

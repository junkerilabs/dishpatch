package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.notification.application.MailPasswordKeyRotation.MailPasswordRotation;
import dev.manish.dishpatch.shared.jobs.TenantJobs;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class MailPasswordKeyRotationTest {

  private final TenantJobs tenants = mock();
  private final TenantMailSettingsService settings = mock();
  private final MailPasswordKeyRotation configuration = new MailPasswordKeyRotation();

  @Test
  void moveAllToPrimaryKey_countsTheTenantsWhosePasswordMoved() {
    when(tenants.forEachActiveTenant(eq(MailPasswordKeyRotation.TASK_NAME), any()))
        .thenAnswer(call -> {
          Consumer<UUID> work = call.getArgument(1);
          work.accept(UUID.randomUUID());
          work.accept(UUID.randomUUID());
          work.accept(UUID.randomUUID());
          return new TenantJobs.Summary(3, 0);
        });
    when(settings.moveToPrimaryKey()).thenReturn(true, false, true);
    MailPasswordRotation rotation = configuration.mailPasswordRotation(tenants, settings);

    assertThat(rotation.moveAllToPrimaryKey()).isEqualTo(2);
  }

  @Test
  void moveAllToPrimaryKey_anyTenantFailing_failsTheRun() {
    when(tenants.forEachActiveTenant(eq(MailPasswordKeyRotation.TASK_NAME), any()))
        .thenReturn(new TenantJobs.Summary(4, 1));
    MailPasswordRotation rotation = configuration.mailPasswordRotation(tenants, settings);

    assertThatIllegalStateException()
        .isThrownBy(rotation::moveAllToPrimaryKey)
        .withMessageContaining("1 tenants");
  }

  @Test
  void task_runsNightlyUnderItsName() {
    MailPasswordRotation rotation = () -> 0;

    assertThat(configuration.mailPasswordKeyRotationTask(rotation).getName())
        .isEqualTo(MailPasswordKeyRotation.TASK_NAME);
  }
}

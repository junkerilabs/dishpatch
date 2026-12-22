package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.payment.PaymentAccountStopped;
import dev.manish.dishpatch.payment.PaymentAccountStopped.Reason;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PaymentAccountAlertsTest {

  private static final Instant NOW = Instant.parse("2026-12-22T23:30:00Z");

  private final UUID tenantId = UUID.randomUUID();
  private final UUID locationId = UUID.randomUUID();
  private final OwnerContacts owners = mock(OwnerContacts.class);
  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final PaymentAccountAlerts alerts =
      new PaymentAccountAlerts(owners, scheduler, Clock.fixed(NOW, ZoneOffset.UTC));
  private TenantContext.Scope tenant;

  @BeforeEach
  void bindTenant() {
    tenant = TenantContext.open(tenantId);
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void eachActiveOwner_getsTheirOwnEmail_now() {
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    when(owners.activeOwnerIds()).thenReturn(List.of(first, second));

    alerts.onStopped(new PaymentAccountStopped(locationId, "acct_1", Reason.CHARGES_DISABLED));

    @SuppressWarnings("unchecked")
    ArgumentCaptor<SchedulableInstance<?>> captor =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler, times(2)).scheduleIfNotExists(captor.capture());
    List<SchedulableInstance<?>> tasks = captor.getAllValues();
    assertThat(tasks)
        .extracting(SchedulableInstance::getId)
        .containsExactly(
            "%s:%s:CHARGES_DISABLED".formatted(locationId, first),
            "%s:%s:CHARGES_DISABLED".formatted(locationId, second));
    PaymentAccountAlertTask data =
        (PaymentAccountAlertTask) tasks.get(1).getTaskInstance().getData();
    assertThat(data.locationId()).isEqualTo(locationId);
    assertThat(data.ownerId()).isEqualTo(second);
    assertThat(data.reason()).isEqualTo(Reason.CHARGES_DISABLED);
    assertThat(data.tenantId()).isEqualTo(tenantId);
    assertThat(tasks)
        .allSatisfy(task -> {
          assertThat(task.getTaskName()).isEqualTo(PaymentAccountAlertTask.TASK.getTaskName());
          assertThat(task.getNextExecutionTime(NOW)).isEqualTo(NOW);
        });
  }

  @Test
  void aRestaurantWithNoActiveOwner_schedulesNothing() {
    when(owners.activeOwnerIds()).thenReturn(List.of());

    alerts.onStopped(new PaymentAccountStopped(locationId, "acct_1", Reason.DISCONNECTED));

    verifyNoInteractions(scheduler);
  }

  @Test
  void disconnections_areScheduledApartFromPauses() {
    UUID owner = UUID.randomUUID();
    when(owners.activeOwnerIds()).thenReturn(List.of(owner));

    alerts.onStopped(new PaymentAccountStopped(locationId, "acct_1", Reason.DISCONNECTED));

    @SuppressWarnings("unchecked")
    ArgumentCaptor<SchedulableInstance<?>> captor =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler).scheduleIfNotExists(captor.capture());
    assertThat(captor.getValue().getId()).endsWith(":DISCONNECTED");
    verify(owners).activeOwnerIds();
    verify(scheduler, times(1)).scheduleIfNotExists(any(SchedulableInstance.class));
  }
}

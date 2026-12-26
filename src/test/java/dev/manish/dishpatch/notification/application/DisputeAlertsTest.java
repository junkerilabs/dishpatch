package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.payment.DisputeOpened;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class DisputeAlertsTest {

  private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

  private final UUID tenantId = UUID.randomUUID();
  private final UUID disputeId = UUID.randomUUID();
  private final OwnerContacts owners = mock(OwnerContacts.class);
  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final DisputeAlerts alerts =
      new DisputeAlerts(owners, scheduler, Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void eachActiveOwner_getsOneTaskPerDispute() {
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    when(owners.activeOwnerIds()).thenReturn(List.of(first, second));

    try (var scope = TenantContext.open(tenantId)) {
      alerts.onOpened(new DisputeOpened(disputeId));
    }

    @SuppressWarnings("unchecked")
    ArgumentCaptor<SchedulableInstance<?>> captor =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler, times(2)).scheduleIfNotExists(captor.capture());
    assertThat(captor.getAllValues())
        .extracting(SchedulableInstance::getId)
        .containsExactly("%s:%s".formatted(disputeId, first), "%s:%s".formatted(disputeId, second));
    DisputeAlertTask data =
        (DisputeAlertTask) captor.getAllValues().getLast().getTaskInstance().getData();
    assertThat(data.disputeId()).isEqualTo(disputeId);
    assertThat(data.ownerId()).isEqualTo(second);
    assertThat(data.tenantId()).isEqualTo(tenantId);
    assertThat(captor.getValue().getNextExecutionTime(NOW)).isEqualTo(NOW);
  }

  @Test
  void restaurantWithNoActiveOwner_schedulesNothing() {
    when(owners.activeOwnerIds()).thenReturn(List.of());

    alerts.onOpened(new DisputeOpened(disputeId));

    verifyNoInteractions(scheduler);
  }
}

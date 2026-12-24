package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import dev.manish.dishpatch.reservation.ReservationBooked;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ReservationEmailsTest {

  private static final Instant NOW = Instant.parse("2027-03-15T12:00:00Z");

  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final ReservationEmails emails =
      new ReservationEmails(scheduler, Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void booking_isConfirmedByOneTaskNamedForIt() {
    UUID reservation = UUID.randomUUID();
    UUID tenant = UUID.randomUUID();

    try (TenantContext.Scope ignored = TenantContext.open(tenant)) {
      emails.onReservationBooked(new ReservationBooked(reservation));
      emails.onReservationBooked(new ReservationBooked(reservation));
    }

    @SuppressWarnings("unchecked")
    ArgumentCaptor<SchedulableInstance<ReservationEmailTask>> scheduled =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler, times(2)).scheduleIfNotExists(scheduled.capture());
    assertThat(scheduled.getAllValues())
        .extracting(instance -> instance.getTaskInstance().getId())
        .containsOnly("%s-BOOKED".formatted(reservation));
    assertThat(scheduled.getValue().getNextExecutionTime(NOW)).isEqualTo(NOW);
    assertThat(scheduled.getValue().getTaskInstance().getData().tenantId()).isEqualTo(tenant);
  }
}

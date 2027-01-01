package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.notification.domain.ReservationEmail;
import dev.manish.dishpatch.reservation.ReservationBooked;
import dev.manish.dishpatch.reservation.ReservationCancelled;
import dev.manish.dishpatch.reservation.ReservationChanged;
import dev.manish.dishpatch.reservation.ReservationStatus;
import dev.manish.dishpatch.reservation.ReservationView;
import dev.manish.dishpatch.reservation.Reservations;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ReservationEmailsTest {

  private static final Instant NOW = Instant.parse("2027-03-08T18:00:00Z");
  private static final Instant FRIDAY_AT_SIX = Instant.parse("2027-03-12T23:00:00Z");
  private static final Duration ONE_DAY = Duration.ofDays(1);

  private final UUID id = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private final UUID tenant = UUID.randomUUID();
  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final Reservations reservations = mock(Reservations.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final ReservationEmails emails =
      new ReservationEmails(scheduler, reservations, locations, Clock.fixed(NOW, ZoneOffset.UTC));

  @BeforeEach
  void locationIsInNewYork() {
    when(locations.find(location))
        .thenReturn(Optional.of(OrderConfirmationMailerTest.location(location)));
    found(FRIDAY_AT_SIX, 4, Optional.of(TestData.email()));
  }

  @Test
  void onlineBooking_isConfirmed_remindedTheDayBefore_andToldToTheLocation() {
    book(true);

    List<SchedulableInstance<ReservationEmailTask>> scheduled = scheduled();
    assertThat(scheduled)
        .extracting(task -> task.getTaskInstance().getData().email())
        .containsExactly(
            ReservationEmail.BOOKED, ReservationEmail.REMINDER, ReservationEmail.LOCATION_BOOKED);
    assertThat(scheduled)
        .extracting(task -> task.getNextExecutionTime(NOW))
        .containsExactly(NOW, FRIDAY_AT_SIX.minus(ONE_DAY), NOW);
    assertThat(scheduled.getFirst().getTaskInstance().getData().tenantId()).isEqualTo(tenant);
  }

  @Test
  void sameBookingSeenTwice_usesTheSameTasks() {
    book(false);
    book(false);

    assertThat(scheduled()).extracting(SchedulableInstance::getId).hasSize(4);
    assertThat(scheduled().stream().map(SchedulableInstance::getId).distinct()).hasSize(2);
  }

  @Test
  void bookingWithinTheDay_getsNoReminder() {
    found(NOW.plus(ONE_DAY), 4, Optional.of(TestData.email()));

    book(false);

    assertThat(kinds()).containsExactly(ReservationEmail.BOOKED);
  }

  @Test
  void phoneBookingWithoutEmail_getsNone() {
    found(FRIDAY_AT_SIX, 4, Optional.empty());

    book(false);
    in(() -> emails.onReservationChanged(new ReservationChanged(id)));
    in(() -> emails.onReservationCancelled(new ReservationCancelled(id, true, false)));

    assertThat(kinds()).isEmpty();
  }

  @Test
  void change_isTold_andNewPartySizeGetsNoSecondReminder() {
    book(false);
    found(FRIDAY_AT_SIX, 6, Optional.of(TestData.email()));
    in(() -> emails.onReservationChanged(new ReservationChanged(id)));

    assertThat(kinds())
        .containsExactly(
            ReservationEmail.BOOKED,
            ReservationEmail.REMINDER,
            ReservationEmail.CHANGED,
            ReservationEmail.REMINDER);
    assertThat(scheduled().get(3).getId()).isEqualTo(scheduled().get(1).getId());
  }

  @Test
  void changeOfPartyAlreadyDue_isNotEmailed() {
    found(NOW, 6, Optional.of(TestData.email()));

    in(() -> emails.onReservationChanged(new ReservationChanged(id)));

    assertThat(kinds()).isEmpty();
  }

  @Test
  void cancellation_isToldToWhoeverDidNotCancel() {
    in(() -> emails.onReservationCancelled(new ReservationCancelled(id, true, false)));
    in(() -> emails.onReservationCancelled(new ReservationCancelled(id, false, true)));

    assertThat(kinds())
        .containsExactly(ReservationEmail.CANCELLED, ReservationEmail.LOCATION_CANCELLED);
  }

  @Test
  void reminder_keepsTheClockTime_acrossTheClockChange() {
    // The clocks go forward on Sunday, March 14, 2027, so the day before is 23 hours earlier.
    Instant sundayAtSix = Instant.parse("2027-03-14T22:00:00Z");

    assertThat(ReservationEmails.dayBefore(sundayAtSix, ZoneId.of("America/New_York")))
        .isEqualTo("2027-03-13T23:00:00Z");
  }

  private void book(boolean tellLocation) {
    in(() -> emails.onReservationBooked(new ReservationBooked(id, tellLocation, true)));
  }

  private void in(Runnable event) {
    try (TenantContext.Scope ignored = TenantContext.open(tenant)) {
      event.run();
    }
  }

  private void found(Instant startsAt, int partySize, Optional<String> email) {
    when(reservations.find(id))
        .thenReturn(
            Optional.of(
                new ReservationView(
                    id,
                    location,
                    ReservationStatus.BOOKED,
                    partySize,
                    startsAt,
                    new ReservationView.Guest("Ana", email, "+12125550123", ""))));
  }

  private List<ReservationEmail> kinds() {
    return scheduled().stream().map(task -> task.getTaskInstance().getData().email()).toList();
  }

  private List<SchedulableInstance<ReservationEmailTask>> scheduled() {
    @SuppressWarnings("unchecked")
    ArgumentCaptor<SchedulableInstance<ReservationEmailTask>> scheduled =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler, atLeast(0)).scheduleIfNotExists(scheduled.capture());
    return scheduled.getAllValues();
  }
}

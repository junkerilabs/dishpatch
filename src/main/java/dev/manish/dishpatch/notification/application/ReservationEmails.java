package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.notification.domain.ReservationEmail;
import dev.manish.dishpatch.reservation.ReservationBooked;
import dev.manish.dishpatch.reservation.ReservationCancelled;
import dev.manish.dishpatch.reservation.ReservationChanged;
import dev.manish.dishpatch.reservation.ReservationView;
import dev.manish.dishpatch.reservation.Reservations;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Schedules the emails about a reservation inside the transaction that changed it (ADR 0013), so a
 * rolled-back change sends nothing. A task's id names the reservation, the email and what the
 * booking then said, so the same event seen twice sends one.
 */
@Component
class ReservationEmails {

  private final SchedulerClient scheduler;
  private final Reservations reservations;
  private final LocationProfiles locations;
  private final Clock clock;

  /**
   * Creates the scheduler of emails.
   *
   * @param scheduler db-scheduler's client
   * @param reservations reads the reservations
   * @param locations gives a location's time zone, for reminders
   * @param clock the time source
   */
  ReservationEmails(
      SchedulerClient scheduler,
      Reservations reservations,
      LocationProfiles locations,
      Clock clock) {
    this.scheduler = scheduler;
    this.reservations = reservations;
    this.locations = locations;
    this.clock = clock;
  }

  /**
   * Schedules a new booking's confirmation and reminder, and tells the location.
   *
   * @param event the booking
   */
  @EventListener
  void onReservationBooked(ReservationBooked event) {
    ReservationView reservation = read(event.reservationId());
    now(reservation, ReservationEmail.BOOKED);
    remind(reservation);
    if (event.tellLocation()) {
      now(reservation, ReservationEmail.LOCATION_BOOKED);
    }
  }

  /**
   * Tells the guest that staff changed their booking, and reminds them of the new time. The
   * reminder of the old time finds the booking moved and sends nothing.
   *
   * @param event the change
   */
  @EventListener
  void onReservationChanged(ReservationChanged event) {
    ReservationView reservation = read(event.reservationId());
    if (reservation.startsAt().isAfter(clock.instant())) {
      now(reservation, ReservationEmail.CHANGED);
      remind(reservation);
    }
  }

  /**
   * Tells whoever did not cancel the booking.
   *
   * @param event the cancellation
   */
  @EventListener
  void onReservationCancelled(ReservationCancelled event) {
    ReservationView reservation = read(event.reservationId());
    if (event.tellGuest()) {
      now(reservation, ReservationEmail.CANCELLED);
    }
    if (event.tellLocation()) {
      now(reservation, ReservationEmail.LOCATION_CANCELLED);
    }
  }

  /**
   * Reminds the guest at the same clock time the day before. A booking made later than that needs
   * no reminder, and a new party size for the same time gets no second one.
   */
  private void remind(ReservationView reservation) {
    String booking = Long.toString(reservation.startsAt().getEpochSecond());
    locations
        .find(reservation.locationId())
        .map(location -> dayBefore(reservation.startsAt(), location.timeZone()))
        .filter(at -> at.isAfter(clock.instant()))
        .ifPresent(at -> schedule(reservation, ReservationEmail.REMINDER, booking, at));
  }

  static Instant dayBefore(Instant startsAt, ZoneId zone) {
    return startsAt.atZone(zone).minusDays(1).toInstant();
  }

  private void now(ReservationView reservation, ReservationEmail email) {
    String booking =
        "%d-%d".formatted(reservation.startsAt().getEpochSecond(), reservation.partySize());
    schedule(reservation, email, booking, clock.instant());
  }

  private void schedule(
      ReservationView reservation, ReservationEmail email, String booking, Instant at) {
    // A phone booking may come without an email address.
    if (!email.isToLocation() && reservation.guest().email().isEmpty()) {
      return;
    }
    scheduler.scheduleIfNotExists(
        ReservationEmailTask.TASK
            .instance("%s-%s-%s".formatted(reservation.id(), email, booking))
            .data(ReservationEmailTask.of(reservation.id(), email, reservation.startsAt()))
            .scheduledTo(at));
  }

  private ReservationView read(UUID reservationId) {
    return reservations
        .find(reservationId)
        .orElseThrow(() -> new IllegalStateException("No reservation %s".formatted(reservationId)));
  }
}

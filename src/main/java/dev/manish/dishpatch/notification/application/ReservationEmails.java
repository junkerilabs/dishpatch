package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.notification.domain.ReservationEmail;
import dev.manish.dishpatch.reservation.ReservationBooked;
import java.time.Clock;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Schedules the emails about a reservation inside the transaction that changed it (ADR 0013), so a
 * rolled-back change sends nothing. The task's id is the reservation and the email, so the same
 * event seen twice sends one.
 */
@Component
class ReservationEmails {

  private final SchedulerClient scheduler;
  private final Clock clock;

  /**
   * Creates the scheduler of emails.
   *
   * @param scheduler db-scheduler's client
   * @param clock the time source
   */
  ReservationEmails(SchedulerClient scheduler, Clock clock) {
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Schedules a new booking's confirmation.
   *
   * @param event the booking
   */
  @EventListener
  void onReservationBooked(ReservationBooked event) {
    scheduler.scheduleIfNotExists(
        ReservationEmailTask.TASK
            .instance("%s-%s".formatted(event.reservationId(), ReservationEmail.BOOKED))
            .data(ReservationEmailTask.of(event.reservationId(), ReservationEmail.BOOKED))
            .scheduledTo(clock.instant()));
  }
}

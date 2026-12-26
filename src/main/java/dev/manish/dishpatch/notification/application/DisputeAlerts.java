package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.payment.DisputeOpened;
import java.time.Clock;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Schedules an email to each active owner about a new dispute (KAN-234), in the transaction that
 * recorded it, so a report that rolls back sends nothing (ADR 0013). There is one task per dispute
 * and owner, so each owner is told once.
 */
@Component
class DisputeAlerts {

  private final OwnerContacts owners;
  private final SchedulerClient scheduler;
  private final Clock clock;

  /**
   * Creates the listener.
   *
   * @param owners the restaurant's owners
   * @param scheduler schedules the emails
   * @param clock when they are due
   */
  DisputeAlerts(OwnerContacts owners, SchedulerClient scheduler, Clock clock) {
    this.owners = owners;
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Schedules the owners' emails.
   *
   * @param event the dispute
   */
  @EventListener
  void onOpened(DisputeOpened event) {
    for (UUID owner : owners.activeOwnerIds()) {
      scheduler.scheduleIfNotExists(
          DisputeAlertTask.TASK
              .instance("%s:%s".formatted(event.disputeId(), owner))
              .data(DisputeAlertTask.of(event.disputeId(), owner))
              .scheduledTo(clock.instant()));
    }
  }
}

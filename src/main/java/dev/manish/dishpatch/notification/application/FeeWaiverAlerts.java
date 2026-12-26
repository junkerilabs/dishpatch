package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.location.FeeWaiverNotice;
import java.time.Clock;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Schedules an email to each active owner when a location's monthly plan stops turning the service
 * fee off (KAN-233), in the transaction of the change, so one that rolls back sends nothing (ADR
 * 0013).
 */
@Component
class FeeWaiverAlerts {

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
  FeeWaiverAlerts(OwnerContacts owners, SchedulerClient scheduler, Clock clock) {
    this.owners = owners;
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Schedules the owners' emails.
   *
   * @param notice what happened to the plan
   */
  @EventListener
  void onNotice(FeeWaiverNotice notice) {
    for (UUID owner : owners.activeOwnerIds()) {
      FeeWaiverAlertTask task = FeeWaiverAlertTask.of(notice, owner);
      scheduler.scheduleIfNotExists(
          FeeWaiverAlertTask.TASK
              .instance(task.instanceId())
              .data(task)
              .scheduledTo(clock.instant()));
    }
  }
}

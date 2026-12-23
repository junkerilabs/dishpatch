package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.payment.PaymentAccountStopped;
import java.time.Clock;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Schedules an email to each active owner when a location can no longer take card payments
 * (KAN-219), in the transaction that recorded the stop, so a stop that rolls back sends nothing
 * (ADR 0013). The payment module publishes the stop only when an account goes from taking payments
 * to not, so each stop gets its own tasks: a kept failure from an earlier stop never holds back the
 * email about a later one.
 */
@Component
class PaymentAccountAlerts {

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
  PaymentAccountAlerts(OwnerContacts owners, SchedulerClient scheduler, Clock clock) {
    this.owners = owners;
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Schedules the owners' emails.
   *
   * @param event the stop
   */
  @EventListener
  void onStopped(PaymentAccountStopped event) {
    UUID stop = UUID.randomUUID();
    for (UUID owner : owners.activeOwnerIds()) {
      scheduler.scheduleIfNotExists(
          PaymentAccountAlertTask.TASK
              .instance("%s:%s".formatted(stop, owner))
              .data(PaymentAccountAlertTask.of(event.locationId(), owner, event.reason()))
              .scheduledTo(clock.instant()));
    }
  }
}

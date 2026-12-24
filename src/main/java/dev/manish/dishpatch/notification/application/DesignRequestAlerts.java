package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.identity.OperatorContacts;
import dev.manish.dishpatch.platform.DesignRequestSent;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import java.time.Clock;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Schedules an email to each active operator when an owner asks for a design change (KAN-312), in
 * the transaction that saved the request, so one that rolls back sends nothing (ADR 0013).
 */
@Component
class DesignRequestAlerts {

  private final OperatorContacts operators;
  private final SchedulerClient scheduler;
  private final Clock clock;

  /**
   * Creates the listener.
   *
   * @param operators the platform's operators
   * @param scheduler schedules the emails
   * @param clock when they are due
   */
  DesignRequestAlerts(OperatorContacts operators, SchedulerClient scheduler, Clock clock) {
    this.operators = operators;
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Schedules the operators' emails.
   *
   * @param event the new request
   */
  @EventListener
  void onSent(DesignRequestSent event) {
    for (UUID operator : operators.activeOperatorIds()) {
      scheduler.scheduleIfNotExists(
          DesignRequestAlertTask.TASK
              .instance("%s:%s".formatted(event.designRequestId(), operator))
              .data(
                  new DesignRequestAlertTask(
                      event.designRequestId(), operator, RequestIdTaskData.currentRequestId()))
              .scheduledTo(clock.instant()));
    }
  }
}

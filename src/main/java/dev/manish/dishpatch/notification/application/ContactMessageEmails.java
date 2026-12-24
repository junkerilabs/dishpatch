package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.inquiry.ContactMessageReceived;
import dev.manish.dishpatch.notification.domain.InquiryEmail;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.time.Clock;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Schedules the emails about a guest's message inside the transaction that wrote it (ADR 0013), so
 * a rolled-back message sends nothing. Each has a task of its own, so one that fails does not send
 * the other again.
 */
@Component
class ContactMessageEmails {

  private final SchedulerClient scheduler;
  private final Clock clock;

  /**
   * Creates the scheduler of emails.
   *
   * @param scheduler db-scheduler's client
   * @param clock the time source
   */
  ContactMessageEmails(SchedulerClient scheduler, Clock clock) {
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Schedules the guest's confirmation and the location's copy.
   *
   * @param event the new message
   */
  @EventListener
  void onContactMessageReceived(ContactMessageReceived event) {
    for (InquiryEmail email : InquiryEmail.values()) {
      scheduler.scheduleIfNotExists(
          ContactMessageEmailTask.TASK
              .instance("%s-%s".formatted(event.messageId(), email))
              .data(
                  new ContactMessageEmailTask(
                      event.messageId(),
                      email,
                      TenantTaskData.currentTenantId(),
                      RequestIdTaskData.currentRequestId()))
              .scheduledTo(clock.instant()));
    }
  }
}

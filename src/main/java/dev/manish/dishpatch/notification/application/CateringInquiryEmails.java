package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.inquiry.CateringInquiryReceived;
import dev.manish.dishpatch.notification.domain.InquiryEmail;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.time.Clock;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Schedules a new catering inquiry's emails inside the transaction that wrote it (ADR 0013), so a
 * rolled-back inquiry sends nothing. Each has a task of its own, so one that fails does not send
 * the other again.
 */
@Component
class CateringInquiryEmails {

  private final SchedulerClient scheduler;
  private final Clock clock;

  /**
   * Creates the scheduler of emails.
   *
   * @param scheduler db-scheduler's client
   * @param clock the time source
   */
  CateringInquiryEmails(SchedulerClient scheduler, Clock clock) {
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Schedules the guest's confirmation and the location's notice.
   *
   * @param event the new inquiry
   */
  @EventListener
  void onCateringInquiryReceived(CateringInquiryReceived event) {
    for (InquiryEmail email : InquiryEmail.values()) {
      scheduler.scheduleIfNotExists(
          CateringInquiryEmailTask.TASK
              .instance("%s-%s".formatted(event.inquiryId(), email))
              .data(
                  new CateringInquiryEmailTask(
                      event.inquiryId(),
                      email,
                      TenantTaskData.currentTenantId(),
                      RequestIdTaskData.currentRequestId()))
              .scheduledTo(clock.instant()));
    }
  }
}

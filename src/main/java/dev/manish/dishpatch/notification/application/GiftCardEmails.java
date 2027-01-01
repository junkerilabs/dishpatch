package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.notification.application.GiftCardEmailTask.Email;
import dev.manish.dishpatch.payment.GiftCardBought;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.time.Clock;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Schedules the emails about a gift card that a guest bought on the website (KAN-500), in the
 * transaction that made the card, so a card that is paid for always reaches its guest.
 */
@Component
class GiftCardEmails {

  private final SchedulerClient scheduler;
  private final Clock clock;

  /**
   * Creates the listener.
   *
   * @param scheduler runs the emails in the background
   * @param clock the time source
   */
  GiftCardEmails(SchedulerClient scheduler, Clock clock) {
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Schedules the emails.
   *
   * @param event the card that was paid for
   */
  @EventListener
  void onGiftCardBought(GiftCardBought event) {
    schedule(event, Email.CARD);
    if (event.withReceipt()) {
      schedule(event, Email.RECEIPT);
    }
  }

  private void schedule(GiftCardBought event, Email email) {
    scheduler.scheduleIfNotExists(
        GiftCardEmailTask.TASK
            .instance("%s-%s".formatted(event.mailing(), email))
            .data(
                new GiftCardEmailTask(
                    event.purchaseId(),
                    email,
                    TenantTaskData.currentTenantId(),
                    RequestIdTaskData.currentRequestId()))
            .scheduledTo(clock.instant()));
  }
}

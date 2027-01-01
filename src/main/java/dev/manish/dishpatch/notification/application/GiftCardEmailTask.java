package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;

/**
 * Sends one email about a gift card that a guest bought on the website (KAN-500). The data holds
 * ids only; the code and the addresses are read when the task runs.
 *
 * @param purchaseId the purchase
 * @param email which email
 * @param tenantId its restaurant
 * @param requestId the request that caused it, for the logs
 */
public record GiftCardEmailTask(UUID purchaseId, Email email, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<GiftCardEmailTask> TASK =
      TaskDescriptor.of("notification-gift-card-email", GiftCardEmailTask.class);

  /** Which email goes out. */
  public enum Email {
    /** The code, to whom the card is for. */
    CARD,
    /** What the buyer paid. */
    RECEIPT
  }
}

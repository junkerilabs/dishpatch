package dev.manish.dishpatch.payment.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Sends what came off a gift card back to the card that bought it (KAN-500).
 *
 * @param entryId the card's entry, which names the refund
 * @param purchaseId the purchase
 * @param amount how much
 * @param askedAt when staff asked for it
 * @param tenantId its restaurant
 * @param requestId the request that caused it, for the logs
 */
public record GiftCardRefundTask(
    UUID entryId,
    UUID purchaseId,
    BigDecimal amount,
    Instant askedAt,
    UUID tenantId,
    String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<GiftCardRefundTask> TASK =
      TaskDescriptor.of("payment-gift-card-refund", GiftCardRefundTask.class);
}

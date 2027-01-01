package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.Map;
import java.util.UUID;

/**
 * Asks what became of messages a while after they were handed over, and forgets the phones that no
 * longer have the app (KAN-371).
 *
 * @param phones each message's receipt and the phone it went to
 * @param tenantId the restaurant
 * @param requestId the request the messages were about, for the logs
 */
public record PushReceiptTask(Map<String, UUID> phones, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<PushReceiptTask> TASK =
      TaskDescriptor.of("notification-push-receipt", PushReceiptTask.class);

  /** Copies the receipts. */
  public PushReceiptTask {
    phones = Map.copyOf(phones);
  }
}

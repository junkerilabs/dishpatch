package dev.manish.dishpatch.payment.application;

import java.util.UUID;

/**
 * A Stripe event of this restaurant names a payment or refund not stored yet (KAN-255). Its task
 * retries it with backoff, since the record may not have committed when the webhook arrived.
 */
public class UnknownStripeObjectException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param eventId the stored event
   * @param eventType Stripe's event type
   */
  public UnknownStripeObjectException(UUID eventId, String eventType) {
    super(
        """
        Stripe event %s of type %s names a payment or refund of this restaurant that is not \
        stored yet; the task will retry it\
        """
            .formatted(eventId, eventType));
  }
}

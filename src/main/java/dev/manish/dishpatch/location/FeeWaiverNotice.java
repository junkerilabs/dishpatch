package dev.manish.dishpatch.location;

import java.time.Instant;
import java.util.UUID;

/**
 * Published when the owners must know that their monthly plan stops turning the Dishpatch fee off
 * (KAN-233): ahead of time when the plan is cancelled or a payment fails, and again when the paid
 * period is over. Sent in the transaction of the change.
 *
 * @param locationId the location on the plan
 * @param reason what happened
 * @param endsAt when the fee comes back, or came back
 */
public record FeeWaiverNotice(UUID locationId, Reason reason, Instant endsAt) {

  /** What happened to the plan. */
  public enum Reason {
    /** The plan was cancelled; the paid period still runs. */
    CANCELED,
    /** A payment failed; the paid period still runs. */
    PAYMENT_FAILED,
    /** The paid period is over and online orders carry the fee again. */
    ENDED
  }
}

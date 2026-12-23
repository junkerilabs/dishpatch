package dev.manish.dishpatch.payment;

import java.util.UUID;

/**
 * Published when a location's connected Stripe account can no longer take card payments (KAN-219):
 * Stripe turned charges off, or the restaurant disconnected the account. Online card checkout is
 * refused from then on and cash ordering still works. Sent in the processing transaction; listen
 * with {@code @TransactionalEventListener} to act only once it commits, such as to tell the owner.
 *
 * @param locationId the location
 * @param accountId Stripe's id for the connected account
 * @param reason why it stopped
 */
public record PaymentAccountStopped(UUID locationId, String accountId, Reason reason) {

  /** Why the account stopped taking payments. */
  public enum Reason {
    /** Stripe turned charges off, usually because it needs more information. */
    CHARGES_DISABLED,
    /** The restaurant disconnected the account from Dishpatch. */
    DISCONNECTED
  }
}

package dev.manish.dishpatch.platform;

/**
 * Where the billing of a location's plan (KAN-162) or of an extra (KAN-412) stands, as a platform
 * operator sets it.
 */
public enum SubscriptionStatus {
  /** On a free trial, until its end date if it has one. */
  TRIALING,
  /** Paid, through its paid-through date if it has one; open-ended without. */
  ACTIVE,
  /** A payment is overdue. */
  PAST_DUE,
  /** Stopped for now. */
  PAUSED,
  /** Ended. */
  CANCELED
}

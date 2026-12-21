package dev.manish.dishpatch.location.domain;

/** Where a location's billing stands, as a platform operator sets it (KAN-162). */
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

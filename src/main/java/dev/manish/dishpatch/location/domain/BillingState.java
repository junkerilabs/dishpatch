package dev.manish.dishpatch.location.domain;

import java.time.Duration;
import java.time.Instant;

/**
 * What a location's billing means for its restaurant now (KAN-162): a state and, when something
 * needs the owner's attention, a warning. Nothing is blocked; billing only warns.
 *
 * @param state where billing stands, with trial and paid-period dates taken into account
 * @param warning what to tell the owner, or {@code null}
 * @param daysLeft days left in a trial or paid period, negative once past, or {@code null}
 */
public record BillingState(State state, String warning, Integer daysLeft) {

  private static final int WARN_DAYS = 3;

  private static final long DAY_SECONDS = Duration.ofDays(1).toSeconds();

  /**
   * The state of a location's billing.
   *
   * @param billing the location's billing, or {@code null} when it has none
   * @param now the current time
   * @return the state
   */
  public static BillingState of(LocationSubscription.Billing billing, Instant now) {
    if (billing == null) {
      return new BillingState(State.NONE, null, null);
    }
    return switch (billing.status()) {
      case TRIALING -> trial(billing.trialEndsAt(), now);
      case ACTIVE -> paid(billing.paidThrough(), now);
      case PAST_DUE ->
          new BillingState(
              State.PAST_DUE,
              "Payment is overdue. Contact support to keep this location running.",
              null);
      case PAUSED -> new BillingState(State.PAUSED, "This location's plan is paused.", null);
      case CANCELED ->
          new BillingState(State.CANCELED, "This location's plan has been canceled.", null);
    };
  }

  private static BillingState trial(Instant endsAt, Instant now) {
    if (endsAt == null) {
      return new BillingState(State.TRIAL, null, null);
    }
    int days = daysUntil(endsAt, now);
    if (days < 0) {
      return new BillingState(
          State.TRIAL_EXPIRED, "The free trial has ended. Contact support to choose a plan.", days);
    }
    if (days <= WARN_DAYS) {
      return new BillingState(
          State.TRIAL_ENDING,
          "The free trial ends in %d %s.".formatted(days, days == 1 ? "day" : "days"),
          days);
    }
    return new BillingState(State.TRIAL, null, days);
  }

  private static BillingState paid(Instant through, Instant now) {
    if (through == null) {
      return new BillingState(State.FREE, null, null);
    }
    int days = daysUntil(through, now);
    if (days < 0) {
      return new BillingState(
          State.RENEWAL_DUE, "The plan's paid period has ended. Contact support to renew.", days);
    }
    return new BillingState(State.ACTIVE, null, days);
  }

  /**
   * Whole days until a time: rounded up while it is ahead, so the last hours still count as a day,
   * and rounded down once it has passed, so a period that ended an hour ago is already over.
   */
  private static int daysUntil(Instant time, Instant now) {
    long seconds = Duration.between(now, time).toSeconds();
    return (int)
        (seconds < 0 ? Math.floorDiv(seconds, DAY_SECONDS) : Math.ceilDiv(seconds, DAY_SECONDS));
  }

  /** Where a location's billing stands. */
  public enum State {
    /** No billing record yet. */
    NONE,
    /** Active with no end date, such as a grandfathered location. */
    FREE,
    /** On a trial with more than three days left, or with no end date. */
    TRIAL,
    /** On a trial with three days or fewer left. */
    TRIAL_ENDING,
    /** The trial's end has passed. */
    TRIAL_EXPIRED,
    /** Paid, with the paid period still running. */
    ACTIVE,
    /** Paid through a date that has passed. */
    RENEWAL_DUE,
    /** A payment is overdue. */
    PAST_DUE,
    /** Stopped for now. */
    PAUSED,
    /** Ended. */
    CANCELED
  }
}

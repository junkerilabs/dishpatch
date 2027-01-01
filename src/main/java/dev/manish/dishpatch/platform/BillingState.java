package dev.manish.dishpatch.platform;

import java.time.Duration;
import java.time.Instant;

/**
 * What the billing of a location's plan (KAN-162) or of an extra (KAN-412) means for the restaurant
 * now: a state and, when something needs the owner's attention, a warning. It only warns; what
 * stops, if anything, is for whoever sells it to say.
 *
 * @param state where billing stands, with trial and paid-period dates taken into account
 * @param warning what to tell the owner, or {@code null}
 * @param daysLeft days left in a trial or paid period, negative once past, or {@code null}
 */
public record BillingState(State state, String warning, Integer daysLeft) {

  private static final int WARN_DAYS = 3;

  private static final long DAY_SECONDS = Duration.ofDays(1).toSeconds();

  /**
   * The state of something without a billing record.
   *
   * @return the state
   */
  public static BillingState none() {
    return new BillingState(State.NONE, null, null);
  }

  /**
   * The state of a billing record.
   *
   * @param status what the operator set
   * @param trialEndsAt when a trial ends, or {@code null} when it does not
   * @param paidThrough when the paid period ends, or {@code null} when it does not
   * @param now the current time
   * @param warnings what to tell the owner
   * @return the state
   */
  public static BillingState of(
      SubscriptionStatus status,
      Instant trialEndsAt,
      Instant paidThrough,
      Instant now,
      Warnings warnings) {
    return switch (status) {
      case TRIALING -> trial(trialEndsAt, now, warnings);
      case ACTIVE -> paid(paidThrough, now, warnings);
      case PAST_DUE -> new BillingState(State.PAST_DUE, warnings.pastDue(), null);
      case PAUSED -> new BillingState(State.PAUSED, warnings.paused(), null);
      case CANCELED -> new BillingState(State.CANCELED, warnings.canceled(), null);
    };
  }

  private static BillingState trial(Instant endsAt, Instant now, Warnings warnings) {
    if (endsAt == null) {
      return new BillingState(State.TRIAL, null, null);
    }
    int days = daysUntil(endsAt, now);
    if (days < 0) {
      return new BillingState(State.TRIAL_EXPIRED, warnings.trialExpired(), days);
    }
    if (days <= WARN_DAYS) {
      return new BillingState(
          State.TRIAL_ENDING,
          "The free trial ends in %d %s.".formatted(days, days == 1 ? "day" : "days"),
          days);
    }
    return new BillingState(State.TRIAL, null, days);
  }

  private static BillingState paid(Instant through, Instant now, Warnings warnings) {
    if (through == null) {
      return new BillingState(State.FREE, null, null);
    }
    int days = daysUntil(through, now);
    if (days < 0) {
      return new BillingState(State.RENEWAL_DUE, warnings.renewalDue(), days);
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

  /**
   * What to tell the owner in each state that needs their attention.
   *
   * @param pastDue a payment is overdue
   * @param paused it is stopped for now
   * @param canceled it has ended, or ends with the paid period
   * @param trialExpired the trial is over
   * @param renewalDue the paid period is over
   */
  public record Warnings(
      String pastDue, String paused, String canceled, String trialExpired, String renewalDue) {}

  /** Where billing stands. */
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

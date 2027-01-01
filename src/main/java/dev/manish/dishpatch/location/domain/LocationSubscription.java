package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.platform.BillingState;
import dev.manish.dishpatch.platform.SubscriptionStatus;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A location's plan and billing state (KAN-162). Billing is manual: a platform operator sets it,
 * and it only drives warnings to the restaurant.
 */
@Entity
@Table(name = "location_subscriptions")
public class LocationSubscription extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false)
  private UUID planId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private SubscriptionStatus status;

  private Instant trialEndsAt;

  private Instant paidThrough;

  private Instant canceledAt;

  private String note;

  @Column(nullable = false)
  private boolean feeWaiverRunning;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected LocationSubscription() {}

  /**
   * A location's first billing state.
   *
   * @param locationId the location
   * @param billing the plan, status and dates
   * @param now the current time, kept when the status is canceled
   */
  public LocationSubscription(UUID locationId, Billing billing, Instant now) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    apply(billing, now);
  }

  /**
   * Replaces the plan, status, dates and note.
   *
   * @param billing the new state
   * @param now the current time, kept as the cancel time when the status becomes canceled
   */
  public void change(Billing billing, Instant now) {
    apply(billing, now);
  }

  private void apply(Billing billing, Instant now) {
    Objects.requireNonNull(billing, "billing");
    if (billing.status() == SubscriptionStatus.CANCELED) {
      this.canceledAt = status == SubscriptionStatus.CANCELED ? canceledAt : now;
    } else {
      this.canceledAt = null;
    }
    this.planId = billing.planId();
    this.status = billing.status();
    this.trialEndsAt = billing.trialEndsAt();
    this.paidThrough = billing.paidThrough();
    this.note = billing.note();
  }

  /** Notes that the plan turned the Dishpatch fee off (KAN-233). */
  public void startFeeWaiver() {
    this.feeWaiverRunning = true;
  }

  /**
   * Notes that the plan no longer turns the Dishpatch fee off.
   *
   * @return false when it did not, so its end is handled once
   */
  public boolean endFeeWaiver() {
    boolean ended = feeWaiverRunning;
    this.feeWaiverRunning = false;
    return ended;
  }

  /**
   * The location.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * The plan, status, dates and note.
   *
   * @return the billing state
   */
  public Billing getBilling() {
    return new Billing(planId, status, trialEndsAt, paidThrough, note);
  }

  /**
   * When the status became canceled.
   *
   * @return the time, or empty while not canceled
   */
  public Optional<Instant> getCanceledAt() {
    return Optional.ofNullable(canceledAt);
  }

  /**
   * The version an {@code If-Match} names.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  /**
   * A location's plan, status and dates.
   *
   * @param planId the plan
   * @param status where billing stands
   * @param trialEndsAt when a trial ends; none means it does not end
   * @param paidThrough when the paid period ends; none means it does not end
   * @param note the operator's note, up to 500 characters
   */
  public record Billing(
      UUID planId,
      SubscriptionStatus status,
      Instant trialEndsAt,
      Instant paidThrough,
      String note) {

    /** The longest note kept. */
    public static final int MAX_NOTE_LENGTH = 500;

    private static final BillingState.Warnings WARNINGS =
        new BillingState.Warnings(
            "Payment is overdue. Contact support to keep this location running.",
            "This location's plan is paused.",
            "This location's plan has been canceled.",
            "The free trial has ended. Contact support to choose a plan.",
            "The plan's paid period has ended. Contact support to renew.");

    /**
     * Checks the state.
     *
     * @throws IllegalArgumentException when the note is too long
     */
    public Billing {
      Objects.requireNonNull(planId, "planId");
      Objects.requireNonNull(status, "status");
      if (note != null) {
        note = note.strip();
        if (note.isEmpty()) {
          note = null;
        } else if (note.length() > MAX_NOTE_LENGTH) {
          throw new IllegalArgumentException("A note has at most 500 characters");
        }
      }
    }

    /**
     * What the billing means for the restaurant now. Nothing is blocked; it only warns.
     *
     * @param now the current time
     * @return the state and the warning, if there is one
     */
    public BillingState state(Instant now) {
      return BillingState.of(status, trialEndsAt, paidThrough, now, WARNINGS);
    }

    /**
     * Whether what the restaurant paid for still runs (KAN-233): an active plan until its paid
     * period ends, if it does, and a cancelled or overdue one only while a paid period is left.
     * Trials and paused plans are not paid for.
     *
     * @param now the current time
     * @return true while it runs
     */
    public boolean paidPeriodRuns(Instant now) {
      return switch (status) {
        case ACTIVE -> paidThrough == null || now.isBefore(paidThrough);
        case PAST_DUE, CANCELED -> paidThrough != null && now.isBefore(paidThrough);
        case TRIALING, PAUSED -> false;
      };
    }
  }
}

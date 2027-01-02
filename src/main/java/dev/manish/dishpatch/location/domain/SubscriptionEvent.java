package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.platform.SubscriptionStatus;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;

/** One change to a location's billing, kept as history (KAN-162). Never changed afterwards. */
@Entity
@Table(name = "location_subscription_events")
public class SubscriptionEvent extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Enumerated(EnumType.STRING)
  @Column(updatable = false)
  private SubscriptionStatus fromStatus;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private SubscriptionStatus toStatus;

  @Column(updatable = false)
  private UUID fromPlanId;

  @Column(nullable = false, updatable = false)
  private UUID toPlanId;

  @Column(updatable = false)
  private String note;

  @Column(updatable = false)
  private UUID operatorId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected SubscriptionEvent() {}

  /**
   * Records a change.
   *
   * @param locationId the location
   * @param before the state before, or {@code null} for the first one
   * @param after the state after
   * @param operatorId the operator who made it
   */
  public SubscriptionEvent(
      UUID locationId,
      LocationSubscription.Billing before,
      LocationSubscription.Billing after,
      UUID operatorId) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.fromStatus = before == null ? null : before.status();
    this.fromPlanId = before == null ? null : before.planId();
    this.toStatus = after.status();
    this.toPlanId = after.planId();
    this.note = after.note();
    this.operatorId = operatorId;
  }

  /**
   * The status before the change.
   *
   * @return the status, or {@code null} for the first change
   */
  public SubscriptionStatus getFromStatus() {
    return fromStatus;
  }

  /**
   * The status after the change.
   *
   * @return the status
   */
  public SubscriptionStatus getToStatus() {
    return toStatus;
  }

  /**
   * The plan before the change.
   *
   * @return the plan id, or {@code null} for the first change
   */
  public UUID getFromPlanId() {
    return fromPlanId;
  }

  /**
   * The plan after the change.
   *
   * @return the plan id
   */
  public UUID getToPlanId() {
    return toPlanId;
  }

  /**
   * The operator's note at the time.
   *
   * @return the note, or {@code null}
   */
  public String getNote() {
    return note;
  }

  /**
   * The operator who made the change.
   *
   * @return the operator's id
   */
  public UUID getOperatorId() {
    return operatorId;
  }
}

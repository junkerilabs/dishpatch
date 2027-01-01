package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.platform.SubscriptionStatus;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** One change to an extra, kept as history (KAN-412). Never changed afterwards. */
@Entity
@Table(name = "extra_subscription_events")
public class ExtraEvent extends TenantOwnedEntity {

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private Extra extra;

  @Column(updatable = false)
  private UUID locationId;

  @Enumerated(EnumType.STRING)
  @Column(updatable = false)
  private SubscriptionStatus fromStatus;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private SubscriptionStatus toStatus;

  @Column(updatable = false)
  private BigDecimal fromMonthlyPrice;

  @Column(nullable = false, updatable = false)
  private BigDecimal toMonthlyPrice;

  @Column(updatable = false)
  private String note;

  @Column(nullable = false, updatable = false)
  private UUID operatorId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected ExtraEvent() {}

  /**
   * Records a change.
   *
   * @param after the extra after it
   * @param before its billing before, or {@code null} when it was turned on for the first time
   * @param operatorId the operator who made it
   */
  public ExtraEvent(ExtraSubscription after, ExtraSubscription.Change before, UUID operatorId) {
    this.extra = after.getExtra();
    this.locationId = after.getLocationId().orElse(null);
    this.fromStatus = before == null ? null : before.status();
    this.fromMonthlyPrice = before == null ? null : before.monthlyPrice();
    this.toStatus = after.getBilling().status();
    this.toMonthlyPrice = after.getBilling().monthlyPrice();
    this.note = after.getBilling().note();
    this.operatorId = Objects.requireNonNull(operatorId, "operatorId");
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
   * The monthly price before the change.
   *
   * @return the price, or {@code null} for the first change
   */
  public BigDecimal getFromMonthlyPrice() {
    return fromMonthlyPrice;
  }

  /**
   * The monthly price after the change.
   *
   * @return the price
   */
  public BigDecimal getToMonthlyPrice() {
    return toMonthlyPrice;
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

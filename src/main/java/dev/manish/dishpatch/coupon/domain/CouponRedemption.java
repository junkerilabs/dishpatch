package dev.manish.dishpatch.coupon.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;

/**
 * One order's use of a coupon. It counts toward the coupon's limits while reserved or used, and
 * stops counting once released (BR-014).
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "coupon_redemptions")
public class CouponRedemption extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID couponId;

  @Column(nullable = false, updatable = false)
  private UUID orderId;

  @Column(updatable = false)
  private UUID customerId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private RedemptionStatus status;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected CouponRedemption() {}

  private CouponRedemption(UUID couponId, UUID orderId, UUID customerId) {
    this.couponId = Objects.requireNonNull(couponId, "couponId");
    this.orderId = Objects.requireNonNull(orderId, "orderId");
    this.customerId = customerId;
    this.status = RedemptionStatus.RESERVED;
  }

  /**
   * Holds a use of a coupon for an order that waits for its payment.
   *
   * @param couponId the coupon
   * @param orderId the order
   * @param customerId the signed-in customer, or null for a guest
   * @return the reserved use
   */
  public static CouponRedemption reserve(UUID couponId, UUID orderId, UUID customerId) {
    return new CouponRedemption(couponId, orderId, customerId);
  }

  /**
   * Keeps the use for good once the order is paid. A released use stays released.
   *
   * @return true when the status changed
   */
  public boolean markUsed() {
    if (status != RedemptionStatus.RESERVED) {
      return false;
    }
    status = RedemptionStatus.USED;
    return true;
  }

  /**
   * Gives the use back. Releasing a released use changes nothing.
   *
   * @return true when the status changed, so the coupon's count goes down by one
   */
  public boolean release() {
    if (status == RedemptionStatus.RELEASED) {
      return false;
    }
    status = RedemptionStatus.RELEASED;
    return true;
  }

  /**
   * The coupon.
   *
   * @return its id
   */
  public UUID getCouponId() {
    return couponId;
  }

  /**
   * Where the use stands.
   *
   * @return the status
   */
  public RedemptionStatus getStatus() {
    return status;
  }
}

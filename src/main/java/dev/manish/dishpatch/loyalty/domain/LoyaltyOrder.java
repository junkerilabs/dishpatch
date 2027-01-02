package dev.manish.dishpatch.loyalty.domain;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Loyalty's record of one member order (KAN-123, KAN-124): what the member spent on it, what it
 * takes off, and the points it promised at placement, so the order table needs no loyalty columns.
 * The breakdown and the signup bonus offered are kept as they were at placement; later changes to
 * the program never change what the order earns.
 *
 * <p>Moves from {@link Status#PLACED} to {@link Status#EARNED} once, and to {@link Status#REVERSED}
 * once a cancel, abandonment or full refund took back what it earned or means it never will. The
 * ledger rows hold the points themselves; this row only says where the order stands.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "loyalty_orders")
public class LoyaltyOrder extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID orderId;

  @Column(nullable = false, updatable = false)
  private UUID memberId;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false, updatable = false)
  private EarnBreakdown earnBreakdown;

  @Column(nullable = false, updatable = false)
  private int pointsPromised;

  @Column(nullable = false, updatable = false)
  private int signupBonus;

  @Column(nullable = false, updatable = false)
  private boolean firstOrder;

  @Column(nullable = false, updatable = false)
  private int pointsRedeemed;

  @Column(updatable = false)
  private UUID rewardId;

  @Column(nullable = false, updatable = false)
  private BigDecimal loyaltyDiscount;

  @Column(nullable = false, updatable = false)
  private Currency currency;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private Status status;

  @Column(nullable = false)
  private int pointsOwed;

  // The part of the order's money that refunds gave back, and so of what it earned.
  @Column(nullable = false)
  private BigDecimal refundedShare = BigDecimal.ZERO;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected LoyaltyOrder() {}

  private LoyaltyOrder(Placement placement) {
    this.orderId = placement.orderId();
    this.memberId = placement.memberId();
    this.locationId = placement.locationId();
    this.earnBreakdown = placement.earn();
    this.pointsPromised = placement.earn().total();
    this.signupBonus = placement.signupBonus();
    this.firstOrder = placement.firstOrder();
    this.pointsRedeemed = placement.pointsRedeemed();
    this.rewardId = placement.rewardId();
    this.loyaltyDiscount = placement.discount().amount();
    this.currency = placement.discount().currency();
    this.status = Status.PLACED;
  }

  /**
   * Records a member order as it is placed.
   *
   * @param placement what the order spent, takes off and promised
   * @return the record, not yet saved
   */
  public static LoyaltyOrder place(Placement placement) {
    return new LoyaltyOrder(placement);
  }

  /**
   * The order.
   *
   * @return the order's id
   */
  public UUID getOrderId() {
    return orderId;
  }

  /**
   * The member who placed it.
   *
   * @return the member's id
   */
  public UUID getMemberId() {
    return memberId;
  }

  /**
   * The location the order is for.
   *
   * @return the location's id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * What the order earns once paid or completed, as worked out at placement.
   *
   * @return the breakdown
   */
  public EarnBreakdown getEarnBreakdown() {
    return earnBreakdown;
  }

  /**
   * The signup bonus the program offered when the order was placed. The order pays it only when it
   * is the member's first to earn points.
   *
   * @return the points, zero when it offered none
   */
  public int getSignupBonus() {
    return signupBonus;
  }

  /**
   * Whether this was the member's first order when it was placed, so it got a first-order bonus.
   *
   * @return true for the first order
   */
  public boolean isFirstOrder() {
    return firstOrder;
  }

  /**
   * The points spent on the order.
   *
   * @return the points, zero when none
   */
  public int getPointsRedeemed() {
    return pointsRedeemed;
  }

  /**
   * The reward bought.
   *
   * @return the reward's id, or empty for pay with points or nothing
   */
  public Optional<UUID> getRewardId() {
    return Optional.ofNullable(rewardId);
  }

  /**
   * What the reward or points took off the order.
   *
   * @return the discount, zero when none
   */
  public Money getLoyaltyDiscount() {
    return new Money(loyaltyDiscount, currency);
  }

  /**
   * Where the order stands.
   *
   * @return the status
   */
  public Status getStatus() {
    return status;
  }

  /**
   * The earned points that a take-back could not cover and that the member owes because of it.
   *
   * @return the points, zero when none
   */
  public int getPointsOwed() {
    return pointsOwed;
  }

  /**
   * The part of the order's money that refunds gave back so far.
   *
   * @return from 0 to 1
   */
  public BigDecimal getRefundedShare() {
    return refundedShare;
  }

  /**
   * How many of some points that the order earned went back, or go back once more of it is
   * refunded.
   *
   * @param points what one row of the ledger gave
   * @param share the part of the order's money that went back, from 0 to 1
   * @return the points, rounded down
   */
  public static int shareOf(int points, BigDecimal share) {
    return BigDecimal.valueOf(points)
        .multiply(share)
        .setScale(0, RoundingMode.FLOOR)
        .intValueExact();
  }

  /**
   * Marks the promised points as posted.
   *
   * @throws IllegalStateException unless the order is {@link Status#PLACED}
   */
  public void earned() {
    if (status != Status.PLACED) {
      throw new IllegalStateException("Order %s is %s, so cannot earn".formatted(orderId, status));
    }
    status = Status.EARNED;
  }

  /**
   * Marks a share of what the order earned, or will earn, as taken back. With all of it the order
   * is reversed: an order that did not earn yet never will.
   *
   * @param share the part of the order's money that went back so far, from 0 to 1
   * @param owed the earned points that the balance could not cover this time, zero or more
   * @throws IllegalStateException if the order is already reversed, or had more taken back
   */
  public void takenBack(BigDecimal share, int owed) {
    if (status == Status.REVERSED
        || owed < 0
        || share.compareTo(refundedShare) < 0
        || share.compareTo(BigDecimal.ONE) > 0) {
      throw new IllegalStateException(
          "Order %s is %s with %s taken back; cannot take back %s with %d points owed"
              .formatted(orderId, status, refundedShare, share, owed));
    }
    refundedShare = share;
    pointsOwed += owed;
    if (share.compareTo(BigDecimal.ONE) == 0) {
      status = Status.REVERSED;
    }
  }

  /** Where an order stands in the program. */
  public enum Status {
    /** Placed; what it spent is spent and what it promised is not yet posted. */
    PLACED,
    /** Its promised points are posted. */
    EARNED,
    /** What it earned is taken back, or it will never earn. */
    REVERSED
  }

  /**
   * What a member order spent, takes off and promised when it was placed.
   *
   * @param orderId the order
   * @param memberId the member
   * @param locationId the location
   * @param earn the points it will earn
   * @param signupBonus the signup bonus the program offers now, zero or more
   * @param firstOrder whether it was the member's first order
   * @param pointsRedeemed the points spent, zero or more
   * @param rewardId the reward bought, or {@code null}
   * @param discount what the reward or points take off, zero or more
   */
  public record Placement(
      UUID orderId,
      UUID memberId,
      UUID locationId,
      EarnBreakdown earn,
      int signupBonus,
      boolean firstOrder,
      int pointsRedeemed,
      UUID rewardId,
      Money discount) {

    /**
     * Checks the parts.
     *
     * @throws IllegalArgumentException if points or the discount are negative, or a reward was
     *     bought with no points
     */
    public Placement {
      Objects.requireNonNull(orderId, "orderId");
      Objects.requireNonNull(memberId, "memberId");
      Objects.requireNonNull(locationId, "locationId");
      Objects.requireNonNull(earn, "earn");
      Objects.requireNonNull(discount, "discount");
      if (pointsRedeemed < 0
          || signupBonus < 0
          || discount.isNegative()
          || (rewardId != null && pointsRedeemed == 0)) {
        throw new IllegalArgumentException(
            "Points and the discount are zero or more, and a reward costs points");
      }
    }
  }
}

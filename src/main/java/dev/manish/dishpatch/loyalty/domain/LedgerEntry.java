package dev.manish.dishpatch.loyalty.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.util.Optional;
import java.util.UUID;

/**
 * One row of the points ledger: points a member gained or lost, why, and the balance it left.
 *
 * <p>Rows are never changed or removed. No column is updatable, so Hibernate never writes an
 * update, and the database refuses an update or delete for every user (V400), so a mistake is put
 * right with a new row, such as an adjustment or a reversal. A member's cached balance always
 * equals the sum of their rows. (Hibernate's {@code @Immutable} is not used: it fails on insert
 * when the database generates the audit times.)
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "loyalty_ledger_entries")
public class LedgerEntry extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID memberId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private Type entryType;

  @Column(nullable = false, updatable = false)
  private int points;

  @Column(nullable = false, updatable = false)
  private int balanceAfter;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private Source sourceType;

  @Column(nullable = false, updatable = false)
  private UUID sourceId;

  @Column(nullable = false, updatable = false)
  private String sourceKey;

  @Column(updatable = false)
  private UUID orderId;

  @Column(updatable = false)
  private UUID campaignId;

  @Column(updatable = false)
  private UUID rewardId;

  @Column(updatable = false)
  private UUID reversesEntryId;

  @Column(updatable = false)
  private String reason;

  @Column(updatable = false)
  private String internalNote;

  @Column(updatable = false)
  private UUID createdBy;

  /** For Hibernate, which creates instances when it loads rows. */
  protected LedgerEntry() {}

  private LedgerEntry(LedgerPosting posting, int balanceAfter) {
    this.memberId = posting.memberId();
    this.entryType = posting.type();
    this.points = posting.points();
    this.balanceAfter = balanceAfter;
    this.sourceType = posting.source();
    this.sourceId = posting.sourceId();
    this.sourceKey = posting.sourceKey();
    this.orderId = posting.orderId();
    this.campaignId = posting.campaignId();
    this.rewardId = posting.rewardId();
    this.reversesEntryId = posting.reversesEntryId();
    this.reason = posting.reason();
    this.internalNote = posting.internalNote();
    this.createdBy = posting.createdBy();
  }

  /**
   * Creates the row for a posting once the member's balance has been changed by it.
   *
   * @param posting what is posted
   * @param balanceAfter the member's balance after the change, zero or more
   * @return the row, not yet saved
   * @throws IllegalArgumentException if the balance is negative
   */
  public static LedgerEntry record(LedgerPosting posting, int balanceAfter) {
    if (balanceAfter < 0) {
      throw new IllegalArgumentException(
          "A balance cannot go below zero, got %d".formatted(balanceAfter));
    }
    return new LedgerEntry(posting, balanceAfter);
  }

  /**
   * The member whose points moved.
   *
   * @return the member's id
   */
  public UUID getMemberId() {
    return memberId;
  }

  /**
   * What kind of change this is.
   *
   * @return the type
   */
  public Type getType() {
    return entryType;
  }

  /**
   * The points gained (positive) or lost (negative).
   *
   * @return the points, never zero
   */
  public int getPoints() {
    return points;
  }

  /**
   * The member's balance once this row applied.
   *
   * @return the balance, zero or more
   */
  public int getBalanceAfter() {
    return balanceAfter;
  }

  /**
   * The source and the key that make this row unique: no two rows share all four in a tenant.
   *
   * @return what caused the row
   */
  public LedgerPosting.Key key() {
    return new LedgerPosting.Key(sourceType, sourceId, entryType, sourceKey);
  }

  /**
   * The order the points belong to.
   *
   * @return the order's id, or empty when no order is involved
   */
  public Optional<UUID> getOrderId() {
    return Optional.ofNullable(orderId);
  }

  /**
   * The campaign that paid a bonus.
   *
   * @return the campaign's id, or empty when no campaign is involved
   */
  public Optional<UUID> getCampaignId() {
    return Optional.ofNullable(campaignId);
  }

  /**
   * The reward the points bought.
   *
   * @return the reward's id, or empty when no reward is involved
   */
  public Optional<UUID> getRewardId() {
    return Optional.ofNullable(rewardId);
  }

  /**
   * The earlier row this one reverses.
   *
   * @return that row's id, or empty when this row reverses no single row
   */
  public Optional<UUID> getReversesEntryId() {
    return Optional.ofNullable(reversesEntryId);
  }

  /**
   * The reason the member sees.
   *
   * @return the reason, or empty when there is none
   */
  public Optional<String> getReason() {
    return Optional.ofNullable(reason);
  }

  /**
   * The note only staff see.
   *
   * @return the note, or empty when there is none
   */
  public Optional<String> getInternalNote() {
    return Optional.ofNullable(internalNote);
  }

  /**
   * The member of staff who made the change, for a manual adjustment.
   *
   * @return the user's id, or empty for changes the system made
   */
  public Optional<UUID> getCreatedBy() {
    return Optional.ofNullable(createdBy);
  }

  /** What caused a row: the record its {@code sourceId} points at. */
  public enum Source {
    /** An order: earning on it, redeeming on it, or reversing either when it is cancelled. */
    ORDER,
    /** A refund of an order, which takes back what the order earned (BR-015). */
    REFUND,
    /** A manual adjustment by staff; the id is made for the adjustment. */
    ADJUSTMENT,
    /** A run of a scheduled job, such as expiry or birthday bonuses. */
    JOB,
    /** The member, for a one-off such as the signup bonus. */
    MEMBER
  }

  /**
   * The kinds of change, with the sign their points must have and what else they move.
   *
   * <p>Lifetime points are the points earned all time; earns, bonuses and adjustments raise them, a
   * reversed earn or signup bonus, points owed paid back and a negative adjustment lower them, and
   * they never go below zero. Activity restarts the expiry clock: legacy counted only earns and
   * redemptions, so a birthday bonus or an adjustment given to an idle member expired the next
   * night; here every bonus and adjustment counts too. Qualifying points, which decide the tier,
   * are earns, campaign and birthday bonuses, reversed earns and points owed paid back.
   */
  public enum Type {
    /** Points an order earned. */
    EARN(1, true, true, true),
    /** A campaign's extra points on an order. */
    CAMPAIGN_BONUS(1, true, true, true),
    /** The welcome bonus, paid with the member's first order that earns points. */
    SIGNUP_BONUS(1, true, true, false),
    /** A birthday campaign's bonus. */
    BIRTHDAY_BONUS(1, true, true, true),
    /** Points spent on an order. */
    REDEEM(-1, false, true, false),
    /** Spent points given back when the order is cancelled or refunded. */
    REDEEM_REVERSAL(1, false, false, false),
    /** Earned points taken back when the order is cancelled or refunded. */
    EARN_REVERSAL(-1, true, false, true),
    /**
     * A signup bonus taken back with the order that paid it; unlike a reversed earn it leaves the
     * qualifying points alone, as the bonus never counted toward a tier.
     */
    SIGNUP_BONUS_REVERSAL(-1, true, false, false),
    /** A manual change by staff, either way. */
    ADJUSTMENT(0, true, true, false),
    /** The whole balance expiring after the inactivity period. */
    EXPIRY(-1, false, false, false),
    /**
     * Points owed paid back from an order's earnings: the part of an earlier take-back that the
     * balance could not cover (BR-015), so it counts like the reversed earn it completes.
     */
    OWED_RECOVERY(-1, true, false, true);

    private final int sign;
    private final boolean movesLifetime;
    private final boolean activity;
    private final boolean qualifying;

    /** Binds each type to its sign (0 for either) and what else it moves. */
    Type(int sign, boolean movesLifetime, boolean activity, boolean qualifying) {
      this.sign = sign;
      this.movesLifetime = movesLifetime;
      this.activity = activity;
      this.qualifying = qualifying;
    }

    /**
     * Whether a row of this type may carry the given points.
     *
     * @param points the signed points
     * @return true for non-zero points with the type's sign
     */
    public boolean allows(int points) {
      return points != 0 && (sign == 0 || Integer.signum(points) == sign);
    }

    /**
     * Whether rows of this type move the member's lifetime points by their points.
     *
     * @return true when they do
     */
    public boolean movesLifetime() {
      return movesLifetime;
    }

    /**
     * Whether rows of this type count as activity and so restart the expiry clock.
     *
     * @return true when they do
     */
    public boolean isActivity() {
      return activity;
    }

    /**
     * Whether rows of this type count toward the member's tier.
     *
     * @return true when they do
     */
    public boolean isQualifying() {
      return qualifying;
    }
  }
}

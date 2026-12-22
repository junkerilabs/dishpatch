package dev.manish.dishpatch.loyalty.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A manager's point adjustment that waits for an owner (KAN-261): larger than one adjustment may
 * be, or more than the manager may add in a day. An owner approves it, which posts the ledger row,
 * or declines it; either happens once. One nobody decided within {@link #EXPIRES_AFTER} expires.
 * While it waits, and once approved, the points it adds count toward its manager's daily total.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "loyalty_pending_adjustments")
public class PendingAdjustment extends TenantOwnedEntity {

  /** How long a request waits for an owner before the nightly run expires it. */
  public static final Duration EXPIRES_AFTER = Duration.ofDays(7);

  @Column(nullable = false, updatable = false)
  private UUID memberId;

  @Column(nullable = false, updatable = false)
  private int points;

  @Column(nullable = false, updatable = false)
  private String reason;

  @Column(updatable = false)
  private String internalNote;

  @Column(nullable = false, updatable = false)
  private UUID requestedBy;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private Why why;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private Status status;

  @Column private UUID decidedBy;

  @Column private Instant decidedAt;

  @Column private UUID entryId;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected PendingAdjustment() {}

  private PendingAdjustment(
      UUID memberId, int points, String reason, String internalNote, UUID requestedBy, Why why) {
    this.memberId = Objects.requireNonNull(memberId);
    this.points = points;
    this.reason = Objects.requireNonNull(reason);
    this.internalNote = internalNote;
    this.requestedBy = Objects.requireNonNull(requestedBy);
    this.why = Objects.requireNonNull(why);
    this.status = Status.PENDING;
  }

  /**
   * Keeps a manager's adjustment for an owner to decide.
   *
   * @param memberId the member
   * @param points the signed points, not zero
   * @param reason what the member will be told
   * @param internalNote what only staff see, or {@code null}
   * @param requestedBy the manager
   * @param why which of the manager's limits it is over
   * @return the request, not yet saved
   */
  public static PendingAdjustment request(
      UUID memberId, int points, String reason, String internalNote, UUID requestedBy, Why why) {
    if (points == 0) {
      throw new IllegalArgumentException("An adjustment adds or removes points");
    }
    return new PendingAdjustment(memberId, points, reason, internalNote, requestedBy, why);
  }

  /**
   * Records an owner's approval and the ledger row it posted.
   *
   * @param ownerId the owner
   * @param entry the ledger row
   * @param at when
   * @throws IllegalStateException unless it is {@link Status#PENDING}
   */
  public void approve(UUID ownerId, UUID entry, Instant at) {
    decide(Status.APPROVED, ownerId, at);
    this.entryId = Objects.requireNonNull(entry);
  }

  /**
   * Records an owner's refusal.
   *
   * @param ownerId the owner
   * @param at when
   * @throws IllegalStateException unless it is {@link Status#PENDING}
   */
  public void decline(UUID ownerId, Instant at) {
    decide(Status.DECLINED, ownerId, at);
  }

  /**
   * Records that nobody decided in time.
   *
   * @param at when
   * @throws IllegalStateException unless it is {@link Status#PENDING}
   */
  public void expire(Instant at) {
    decide(Status.EXPIRED, null, at);
  }

  private void decide(Status outcome, UUID ownerId, Instant at) {
    if (status != Status.PENDING) {
      throw new IllegalStateException("Already %s".formatted(status));
    }
    this.status = outcome;
    this.decidedBy = outcome == Status.EXPIRED ? null : Objects.requireNonNull(ownerId);
    this.decidedAt = Objects.requireNonNull(at);
  }

  /**
   * The member.
   *
   * @return the member's id
   */
  public UUID getMemberId() {
    return memberId;
  }

  /**
   * The points.
   *
   * @return the signed points
   */
  public int getPoints() {
    return points;
  }

  /**
   * What the member will be told.
   *
   * @return the reason
   */
  public String getReason() {
    return reason;
  }

  /**
   * What only staff see.
   *
   * @return the note, if any
   */
  public Optional<String> getInternalNote() {
    return Optional.ofNullable(internalNote);
  }

  /**
   * The manager who asked.
   *
   * @return the user id
   */
  public UUID getRequestedBy() {
    return requestedBy;
  }

  /**
   * Which limit it is over.
   *
   * @return the limit
   */
  public Why getWhy() {
    return why;
  }

  /**
   * Where it stands.
   *
   * @return the status
   */
  public Status getStatus() {
    return status;
  }

  /**
   * The owner who decided.
   *
   * @return the user id, once approved or declined
   */
  public Optional<UUID> getDecidedBy() {
    return Optional.ofNullable(decidedBy);
  }

  /**
   * When an owner decided.
   *
   * @return the time, once decided
   */
  public Optional<Instant> getDecidedAt() {
    return Optional.ofNullable(decidedAt);
  }

  /**
   * The ledger row an approval posted.
   *
   * @return the row's id, once approved
   */
  public Optional<UUID> getEntryId() {
    return Optional.ofNullable(entryId);
  }

  /** Which of a manager's limits an adjustment is over. */
  public enum Why {
    /** More points either way than one manager adjustment may move. */
    OVER_ONE_ADJUSTMENT,
    /** More points added than the manager may add in 24 hours. */
    OVER_DAILY_TOTAL
  }

  /** Where a request stands. */
  public enum Status {
    /** Waiting for an owner. */
    PENDING,
    /** An owner approved it and the points were posted. */
    APPROVED,
    /** An owner declined it; nothing was posted. */
    DECLINED,
    /** Nobody decided within {@link #EXPIRES_AFTER}; nothing was posted. */
    EXPIRED
  }
}

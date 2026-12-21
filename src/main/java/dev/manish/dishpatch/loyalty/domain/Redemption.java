package dev.manish.dishpatch.loyalty.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * Points a member spent, as staff see them (KAN-128): one {@code REDEEM} ledger row, on a catalog
 * reward or as pay with points, and whether it was given back. A read model. Loyalty may not read
 * orders (ADR 0002), so the order's number, total and discount are not part of it; the order id is.
 *
 * @param id the ledger row
 * @param createdAt when the points were spent
 * @param member who spent them
 * @param kind a reward or pay with points
 * @param rewardId the reward bought, or {@code null} for pay with points
 * @param rewardName its name, or {@code null}
 * @param pointsSpent the points spent, a positive number
 * @param orderId the order they were spent on, or {@code null}
 * @param reversedAt when they were given back, or {@code null} while they stay spent
 */
public record Redemption(
    UUID id,
    Instant createdAt,
    LedgerLine.LedgerMember member,
    Kind kind,
    UUID rewardId,
    String rewardName,
    int pointsSpent,
    UUID orderId,
    Instant reversedAt) {

  /** What points were spent on. */
  public enum Kind {
    /** A reward from the catalog. */
    REWARD,
    /** Money off the order, in blocks of points. */
    POINTS
  }
}

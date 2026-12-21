package dev.manish.dishpatch.loyalty.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * One change of a member's tier in force, as staff see it (KAN-127): a refresh that moved them, or
 * an override staff set or cleared. A read model of {@code loyalty_tier_changes}.
 *
 * @param id the change
 * @param fromTierId the tier before, or {@code null}
 * @param fromTierName its name, or {@code null}
 * @param toTierId the tier after, or {@code null}
 * @param toTierName its name, or {@code null}
 * @param reason why
 * @param note what staff wrote, or {@code null}
 * @param createdBy the member of staff, or {@code null} for the system
 * @param createdByName their name, or {@code null}
 * @param createdAt when it happened
 */
public record TierChange(
    UUID id,
    UUID fromTierId,
    String fromTierName,
    UUID toTierId,
    String toTierName,
    Reason reason,
    String note,
    UUID createdBy,
    String createdByName,
    Instant createdAt) {

  /** Why a member's tier changed; the values V400 allows. */
  public enum Reason {
    /** Their points reached a higher tier. */
    QUALIFIED,
    /** Their points fell to a lower tier, or none. */
    DOWNGRADED,
    /** Staff put them in a tier. */
    OVERRIDE_SET,
    /** Staff cleared the tier they had set. */
    OVERRIDE_CLEARED,
    /** Their tier was archived or switched off. */
    TIER_REMOVED
  }
}

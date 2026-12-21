package dev.manish.dishpatch.loyalty.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * One ledger row as staff see it (KAN-127, KAN-128): the row with the names of the member, the
 * campaign or reward it names and the member of staff who made it, and the staff note. A read
 * model; the row itself is a {@link LedgerEntry}.
 *
 * @param id the row
 * @param type the kind of change
 * @param points the points gained or lost
 * @param balanceAfter the balance it left
 * @param reason what the member is told, or {@code null}
 * @param internalNote what only staff see, or {@code null}
 * @param orderId the order, or {@code null}
 * @param campaignId the campaign that paid a bonus, or {@code null}
 * @param campaignName its name, or {@code null}
 * @param rewardId the reward bought, or {@code null}
 * @param rewardName its name, or {@code null}
 * @param createdBy the member of staff who made it, or {@code null} for the system
 * @param createdByName their name, or {@code null}
 * @param createdAt when it was written
 * @param member who it belongs to
 */
public record LedgerLine(
    UUID id,
    LedgerEntry.Type type,
    int points,
    int balanceAfter,
    String reason,
    String internalNote,
    UUID orderId,
    UUID campaignId,
    String campaignName,
    UUID rewardId,
    String rewardName,
    UUID createdBy,
    String createdByName,
    Instant createdAt,
    LedgerMember member) {

  /**
   * The member a row belongs to, as staff know them.
   *
   * @param userId the user who is the member
   * @param name their name
   * @param email their email
   */
  public record LedgerMember(UUID userId, String name, String email) {}
}

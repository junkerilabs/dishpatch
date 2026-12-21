package dev.manish.dishpatch.loyalty.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * Points to post to a member's ledger, with what caused them. Build one with {@link #of} and the
 * {@code with} methods; the ledger turns it into a {@link LedgerEntry} once the balance has moved.
 *
 * @param memberId the member
 * @param type the kind of change
 * @param points the signed points, never zero, with the sign the type needs
 * @param source what caused the change
 * @param sourceId the id of the record that caused it
 * @param sourceKey tells apart rows of one type from one source, such as each campaign's bonus on
 *     an order; empty when one row is enough. Up to 200 characters
 * @param orderId the order involved, or {@code null}
 * @param campaignId the campaign that paid a bonus, or {@code null}
 * @param rewardId the reward bought, or {@code null}
 * @param reversesEntryId the row this one reverses, or {@code null}
 * @param reason what the member sees, 1 to 255 characters, or {@code null}
 * @param internalNote what only staff see, up to 1000 characters, or {@code null}
 * @param createdBy the member of staff who made the change, or {@code null} for the system
 */
public record LedgerPosting(
    UUID memberId,
    LedgerEntry.Type type,
    int points,
    LedgerEntry.Source source,
    UUID sourceId,
    String sourceKey,
    UUID orderId,
    UUID campaignId,
    UUID rewardId,
    UUID reversesEntryId,
    String reason,
    String internalNote,
    UUID createdBy) {

  private static final int SOURCE_KEY_MAX = 200;
  private static final int REASON_MAX = 255;
  private static final int NOTE_MAX = 1000;

  /**
   * Checks the posting.
   *
   * @throws IllegalArgumentException if the points do not fit the type, or a text is too long
   */
  public LedgerPosting {
    Objects.requireNonNull(memberId, "memberId");
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(sourceId, "sourceId");
    Objects.requireNonNull(sourceKey, "sourceKey");
    if (!type.allows(points)) {
      throw new IllegalArgumentException("%s cannot post %d points".formatted(type, points));
    }
    if (sourceKey.length() > SOURCE_KEY_MAX) {
      throw new IllegalArgumentException(
          "A source key is at most %d characters".formatted(SOURCE_KEY_MAX));
    }
    if (reason != null && (reason.isBlank() || reason.length() > REASON_MAX)) {
      throw new IllegalArgumentException("A reason is 1 to %d characters".formatted(REASON_MAX));
    }
    if (internalNote != null && internalNote.length() > NOTE_MAX) {
      throw new IllegalArgumentException(
          "An internal note is at most %d characters".formatted(NOTE_MAX));
    }
  }

  /**
   * Starts a posting with no key, links, reason or author.
   *
   * @param memberId the member
   * @param type the kind of change
   * @param points the signed points
   * @param source what caused the change
   * @param sourceId the id of the record that caused it
   * @return the posting
   */
  public static LedgerPosting of(
      UUID memberId, LedgerEntry.Type type, int points, LedgerEntry.Source source, UUID sourceId) {
    return new LedgerPosting(
        memberId, type, points, source, sourceId, "", null, null, null, null, null, null, null);
  }

  /**
   * The same posting with a source key, for a second row of one type from one source.
   *
   * @param key the key, such as a campaign's id
   * @return the changed posting
   */
  public LedgerPosting withKey(String key) {
    return new LedgerPosting(
        memberId,
        type,
        points,
        source,
        sourceId,
        key,
        orderId,
        campaignId,
        rewardId,
        reversesEntryId,
        reason,
        internalNote,
        createdBy);
  }

  /**
   * The same posting linked to an order.
   *
   * @param order the order's id
   * @return the changed posting
   */
  public LedgerPosting withOrder(UUID order) {
    return new LedgerPosting(
        memberId,
        type,
        points,
        source,
        sourceId,
        sourceKey,
        order,
        campaignId,
        rewardId,
        reversesEntryId,
        reason,
        internalNote,
        createdBy);
  }

  /**
   * The same posting linked to the campaign that paid it.
   *
   * @param campaign the campaign's id
   * @return the changed posting
   */
  public LedgerPosting withCampaign(UUID campaign) {
    return new LedgerPosting(
        memberId,
        type,
        points,
        source,
        sourceId,
        sourceKey,
        orderId,
        campaign,
        rewardId,
        reversesEntryId,
        reason,
        internalNote,
        createdBy);
  }

  /**
   * The same posting linked to the reward it bought.
   *
   * @param reward the reward's id
   * @return the changed posting
   */
  public LedgerPosting withReward(UUID reward) {
    return new LedgerPosting(
        memberId,
        type,
        points,
        source,
        sourceId,
        sourceKey,
        orderId,
        campaignId,
        reward,
        reversesEntryId,
        reason,
        internalNote,
        createdBy);
  }

  /**
   * The same posting marked as the reversal of an earlier row.
   *
   * @param entry the reversed row's id
   * @return the changed posting
   */
  public LedgerPosting reversing(UUID entry) {
    return new LedgerPosting(
        memberId,
        type,
        points,
        source,
        sourceId,
        sourceKey,
        orderId,
        campaignId,
        rewardId,
        entry,
        reason,
        internalNote,
        createdBy);
  }

  /**
   * The same posting with the texts people read.
   *
   * @param memberReason what the member sees, or {@code null}
   * @param staffNote what only staff see, or {@code null}
   * @return the changed posting
   */
  public LedgerPosting withReason(String memberReason, String staffNote) {
    return new LedgerPosting(
        memberId,
        type,
        points,
        source,
        sourceId,
        sourceKey,
        orderId,
        campaignId,
        rewardId,
        reversesEntryId,
        memberReason,
        staffNote,
        createdBy);
  }

  /**
   * The same posting made by a member of staff.
   *
   * @param userId the staff user's id
   * @return the changed posting
   */
  public LedgerPosting by(UUID userId) {
    return new LedgerPosting(
        memberId,
        type,
        points,
        source,
        sourceId,
        sourceKey,
        orderId,
        campaignId,
        rewardId,
        reversesEntryId,
        reason,
        internalNote,
        userId);
  }

  /**
   * The key that makes the row unique in the tenant (V400): posting the same key twice gives back
   * the first row instead of moving the balance again.
   *
   * @return the key
   */
  public Key key() {
    return new Key(source, sourceId, type, sourceKey);
  }

  /**
   * What makes a ledger row unique in a tenant.
   *
   * @param source what caused it
   * @param sourceId the id of the record that caused it
   * @param type the kind of change
   * @param sourceKey the key that tells rows of one type from one source apart, possibly empty
   */
  public record Key(
      LedgerEntry.Source source, UUID sourceId, LedgerEntry.Type type, String sourceKey) {}
}

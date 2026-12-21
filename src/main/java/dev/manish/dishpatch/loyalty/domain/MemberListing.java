package dev.manish.dishpatch.loyalty.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * A member as the staff member list shows them (KAN-127). A read model; the tier is the one in
 * force as of the last tier refresh.
 *
 * @param memberId the member
 * @param userId the user who is the member
 * @param name their name
 * @param email their email
 * @param accountActive whether their account can sign in; false once it is disabled
 * @param joinedAt when they became a member
 * @param balance the points they can spend
 * @param pointsOwed the points they owe from refunds of points already spent (BR-015)
 * @param lifetimePoints the points earned all time
 * @param lastActivityAt the last earn, bonus, redemption or adjustment, or {@code null}
 * @param leftAt when they opted out, or {@code null} while in the program
 * @param tierId the tier in force, or {@code null}
 * @param tierName its name, or {@code null}
 * @param tierOverridden whether that tier is one staff set
 * @param sortName the name as the list sorts it, in lower case
 */
public record MemberListing(
    UUID memberId,
    UUID userId,
    String name,
    String email,
    boolean accountActive,
    Instant joinedAt,
    int balance,
    int pointsOwed,
    int lifetimePoints,
    Instant lastActivityAt,
    Instant leftAt,
    UUID tierId,
    String tierName,
    boolean tierOverridden,
    String sortName) {

  /**
   * The member's value for a sort, which the next page of the list starts after.
   *
   * @param sort the order of the list
   * @return an {@link Integer}, an {@link Instant} or a {@link String}, as {@link MemberSort#parse}
   *     reads it back; a member with no activity sorts as the oldest
   */
  public Object sortValue(MemberSort sort) {
    return switch (sort) {
      case BALANCE -> balance;
      case LIFETIME_POINTS -> lifetimePoints;
      case LAST_ACTIVITY -> lastActivityAt == null ? Instant.EPOCH : lastActivityAt;
      case NAME -> sortName;
      case JOINED -> joinedAt;
    };
  }
}

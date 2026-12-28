package dev.manish.dishpatch.loyalty.api;

import dev.manish.dishpatch.loyalty.application.LoyaltyMemberAdmin.MemberDetail;
import dev.manish.dishpatch.loyalty.domain.LedgerLine;
import dev.manish.dishpatch.loyalty.domain.Redemption;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.web.MaskedContact;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;

/**
 * Which staff see a member's full email address (KAN-262): only owners. Members belong to the whole
 * restaurant, not one location, so every manager-readable loyalty surface — the member list and
 * page, transaction lists and redemptions — masks the address instead of scoping by location. The
 * CSV exports stay owner-only and keep full addresses.
 */
final class MemberEmails {

  /** What a member search looks at; part of an email would reveal what the mask hides (KAN-276). */
  static final String SEARCH = "Part of the member's name, or their whole email";

  private static final String OWNER_AUTHORITY = "ROLE_OWNER";

  private MemberEmails() {}

  /** Whether the caller is an owner, the only role shown full email addresses. */
  static boolean isOwner(Authentication authentication) {
    return AuthorityUtils.authorityListToSet(authentication.getAuthorities())
        .contains(OWNER_AUTHORITY);
  }

  /**
   * Whether lists show the caller full email addresses: an owner. An operator working inside the
   * restaurant sees one by opening the member, which is written to the audit log (KAN-407).
   */
  static boolean showsInLists(Authentication authentication) {
    return isOwner(authentication) && !TokenAudience.OPERATOR_ACCESS.isFor(authentication);
  }

  /** An email with its local part hidden, for callers who do not need the full address. */
  static String mask(String email) {
    return MaskedContact.email(email);
  }

  /** The address as this caller may see it. */
  static String shown(String email, boolean owner) {
    return owner ? email : mask(email);
  }

  /** A member's page as this caller may see it. */
  static MemberDetail shown(MemberDetail member, boolean owner) {
    if (owner) {
      return member;
    }
    return new MemberDetail(
        member.userId(),
        member.name(),
        mask(member.email()),
        member.accountActive(),
        member.standing(),
        member.tierOverride(),
        member.rewardsRedeemed(),
        member.tierChanges(),
        member.version());
  }

  /** A ledger row as this caller may see it. */
  static LedgerLine shown(LedgerLine row, boolean owner) {
    if (owner) {
      return row;
    }
    LedgerLine.LedgerMember member = row.member();
    return new LedgerLine(
        row.id(),
        row.type(),
        row.points(),
        row.balanceAfter(),
        row.reason(),
        row.internalNote(),
        row.orderId(),
        row.campaignId(),
        row.campaignName(),
        row.rewardId(),
        row.rewardName(),
        row.createdBy(),
        row.createdByName(),
        row.createdAt(),
        new LedgerLine.LedgerMember(member.userId(), member.name(), mask(member.email())));
  }

  /** A redemption as this caller may see it. */
  static Redemption shown(Redemption row, boolean owner) {
    if (owner) {
      return row;
    }
    LedgerLine.LedgerMember member = row.member();
    return new Redemption(
        row.id(),
        row.createdAt(),
        new LedgerLine.LedgerMember(member.userId(), member.name(), mask(member.email())),
        row.kind(),
        row.rewardId(),
        row.rewardName(),
        row.pointsSpent(),
        row.orderId(),
        row.reversedAt());
  }
}

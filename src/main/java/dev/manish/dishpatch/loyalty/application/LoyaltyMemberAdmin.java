package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.application.LoyaltyMembership.MemberView;
import dev.manish.dishpatch.loyalty.application.ProgramReads.Program;
import dev.manish.dishpatch.loyalty.application.ProgramReads.Standing;
import dev.manish.dishpatch.loyalty.domain.AdjustmentLimit;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LedgerPosting;
import dev.manish.dishpatch.loyalty.domain.LoyaltyMember;
import dev.manish.dishpatch.loyalty.domain.LoyaltyTier;
import dev.manish.dishpatch.loyalty.domain.MemberListing;
import dev.manish.dishpatch.loyalty.domain.MemberSort;
import dev.manish.dishpatch.loyalty.domain.ProgramTerms;
import dev.manish.dishpatch.loyalty.domain.Tier;
import dev.manish.dishpatch.loyalty.domain.TierChange;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyMemberRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyTierRepository;
import dev.manish.dishpatch.loyalty.infrastructure.MemberDirectory;
import dev.manish.dishpatch.loyalty.infrastructure.MemberDirectory.Keyset;
import dev.manish.dishpatch.loyalty.infrastructure.MemberDirectory.MemberIdentity;
import dev.manish.dishpatch.loyalty.infrastructure.MemberDirectory.MemberSearch;
import dev.manish.dishpatch.loyalty.infrastructure.MemberTiers;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Members for staff (KAN-127, KAN-128): the member list and its export, one member's page, manual
 * adjustments of their points, and setting or clearing the tier staff choose for them.
 *
 * <p>An adjustment is a ledger row of type {@code ADJUSTMENT} posted through {@link LoyaltyLedger},
 * never an edit of the balance, with a reason the member sees and a note only staff see. Owners may
 * adjust up to {@link AdjustmentLimit#OWNER} points at once and managers up to {@link
 * AdjustmentLimit#MANAGER}; an adjustment never takes the balance below zero. A user who is not a
 * member yet becomes one with their first adjustment, as with a first earn. Adjustments and tier
 * overrides are audited, and each override set or cleared is a row in {@code loyalty_tier_changes}.
 */
@Service
public class LoyaltyMemberAdmin {

  /** How many of a member's latest tier changes their page shows. */
  static final int TIER_CHANGES = 20;

  private static final String TARGET = "loyalty_member";

  private final ProgramReads reads;
  private final LoyaltyMembership membership;
  private final LoyaltyLedger ledger;
  private final LoyaltyMemberRepository members;
  private final LoyaltyTierRepository tiers;
  private final MemberDirectory directory;
  private final MemberTiers tierChanges;
  private final LoyaltyLedgerReports ledgerReports;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param reads loads the program and a member's standing
   * @param membership works out a member's standing as they see it
   * @param ledger posts adjustments and makes users members
   * @param members loads and saves members
   * @param tiers names a tier staff set, even after it was archived
   * @param directory lists members with their names
   * @param tierChanges records overrides set and cleared
   * @param ledgerReports records exports in the audit log
   * @param events records adjustments and overrides in the audit log
   */
  public LoyaltyMemberAdmin(
      ProgramReads reads,
      LoyaltyMembership membership,
      LoyaltyLedger ledger,
      LoyaltyMemberRepository members,
      LoyaltyTierRepository tiers,
      MemberDirectory directory,
      MemberTiers tierChanges,
      LoyaltyLedgerReports ledgerReports,
      ApplicationEventPublisher events) {
    this.reads = reads;
    this.membership = membership;
    this.ledger = ledger;
    this.members = members;
    this.tiers = tiers;
    this.directory = directory;
    this.tierChanges = tierChanges;
    this.ledgerReports = ledgerReports;
    this.events = events;
  }

  /**
   * One page of members, read by keyset in the order asked for.
   *
   * @param filter what to find
   * @param sort the order
   * @param descending whether largest, latest or last comes first
   * @param after where the previous page ended, or {@code null} for the first page
   * @param size the most members on the page
   * @return the page
   * @throws DomainException {@code LOYALTY_INVALID_FILTER} when both a tier and no tier are asked
   *     for
   */
  @Transactional(readOnly = true)
  public MemberPage members(
      MemberFilter filter, MemberSort sort, boolean descending, MemberPosition after, int size) {
    Program program = reads.program();
    ProgramTerms terms = program.terms();
    MemberSearch search = search(program, filter, sort, descending);
    List<MemberListing> rows =
        directory.page(
            search, after == null ? null : new Keyset(after.value(), after.memberId()), size + 1);
    List<MemberListing> page = rows.size() > size ? rows.subList(0, size) : rows;
    MemberPosition next =
        rows.size() > size
            ? new MemberPosition(page.getLast().sortValue(sort), page.getLast().memberId())
            : null;
    return new MemberPage(
        page.stream().map(row -> new MemberSummary(row, expiresAt(terms, row))).toList(), next);
  }

  /**
   * Checks an export of the member list and records it in the audit log, before any row is written.
   *
   * @param filter what to find
   * @throws DomainException {@code LOYALTY_INVALID_FILTER} when both a tier and no tier are asked
   *     for
   */
  @Transactional
  public void beginExport(MemberFilter filter) {
    check(filter);
    ledgerReports.audit(LoyaltyLedgerReports.Export.MEMBERS);
  }

  /**
   * Hands the members of an export to a consumer in the order asked for, at most {@value
   * LoyaltyLedgerReports#EXPORT_ROWS}.
   *
   * @param filter what to find
   * @param sort the order
   * @param descending whether largest, latest or last comes first
   * @param rows takes each member
   */
  @Transactional(readOnly = true)
  public void eachMember(
      MemberFilter filter, MemberSort sort, boolean descending, Consumer<MemberSummary> rows) {
    Program program = reads.program();
    ProgramTerms terms = program.terms();
    directory.eachMember(
        search(program, filter, sort, descending),
        LoyaltyLedgerReports.EXPORT_ROWS,
        row -> rows.accept(new MemberSummary(row, expiresAt(terms, row))));
  }

  /**
   * A member's page: who they are, their standing as they see it, the tier staff set, the rewards
   * they redeemed and their latest tier changes.
   *
   * @param userId the user who is the member
   * @return the member, with the version a change must name
   * @throws DomainException {@code LOYALTY_MEMBER_NOT_FOUND} when the user is not a member
   */
  @Transactional(readOnly = true)
  public MemberDetail member(UUID userId) {
    MemberIdentity identity = identity(userId);
    LoyaltyMember member =
        members.findById(identity.memberId()).orElseThrow(() -> notMember(userId));
    Program program = reads.program();
    Standing standing = reads.standing(program, userId);
    MemberView view = membership.me(userId);
    TierOverride override =
        member
            .getTierOverrideId()
            .map(tierId ->
                new TierOverride(
                    tierId,
                    tiers.findById(tierId).map(LoyaltyTier::getName).orElse(null),
                    member.getTierOverrideUntil().orElse(null),
                    standing.overridden()))
            .orElse(null);
    return new MemberDetail(
        userId,
        identity.name(),
        identity.email(),
        identity.accountActive(),
        view,
        override,
        directory.rewardsRedeemed(member.getId()),
        directory.tierChanges(member.getId(), TIER_CHANGES),
        member.getVersion());
  }

  /**
   * Adds or removes points by hand, as one ledger row.
   *
   * @param userId the user; they become a member if they are not one yet
   * @param adjustment the points and texts
   * @param staffId the member of staff making it
   * @param limit what the staff member's role allows at once
   * @return the row posted and the balance it left
   * @throws DomainException {@code LOYALTY_ADJUSTMENT_OVER_LIMIT} when the points are over the
   *     limit, {@code LOYALTY_INSUFFICIENT_POINTS} when they would take the balance below zero, or
   *     {@code LOYALTY_MEMBER_NOT_FOUND} when the tenant has no such user
   */
  @Transactional
  public Adjusted adjust(UUID userId, Adjustment adjustment, UUID staffId, AdjustmentLimit limit) {
    int points = adjustment.points();
    if (!limit.allows(points)) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_ADJUSTMENT_OVER_LIMIT,
          "You can add or remove up to %d points at once.".formatted(limit.points()));
    }
    LoyaltyMember member = ledger.memberFor(userId);
    if (member.getBalance() + (long) points < 0) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_INSUFFICIENT_POINTS,
          "Can't remove %d points; the balance is %d.".formatted(-points, member.getBalance()));
    }
    LedgerEntry entry =
        ledger.post(
            LedgerPosting.of(
                    member.getId(),
                    LedgerEntry.Type.ADJUSTMENT,
                    points,
                    LedgerEntry.Source.ADJUSTMENT,
                    UUID.randomUUID())
                .withReason(adjustment.reason().strip(), blankToNull(adjustment.internalNote()))
                .by(staffId));
    audit("LOYALTY_POINTS_ADJUSTED", member);
    return new Adjusted(
        entry.getId(),
        entry.getPoints(),
        entry.getBalanceAfter(),
        entry.getReason().orElse(null),
        entry.getInternalNote().orElse(null),
        entry.getCreatedAt());
  }

  /**
   * Puts a member in a tier, whatever their points reach, until a time or until cleared.
   *
   * @param userId the user who is the member
   * @param precondition the version the caller read
   * @param tierId the tier, which must be switched on and not archived
   * @param until when it ends, which must be in the future, or {@code null} for until cleared
   * @param note why, or {@code null}
   * @param staffId the member of staff setting it
   * @return the member after the change
   * @throws DomainException {@code LOYALTY_MEMBER_NOT_FOUND}, {@code PRECONDITION_FAILED}, {@code
   *     LOYALTY_TIER_UNKNOWN} or {@code LOYALTY_OVERRIDE_END_PAST}
   */
  @Transactional
  public MemberDetail overrideTier(
      UUID userId, IfMatch precondition, UUID tierId, Instant until, String note, UUID staffId) {
    LoyaltyMember member = load(userId);
    precondition.check(member.getVersion());
    Program program = reads.program();
    if (program.tier(tierId) == null) {
      throw new DomainException(LoyaltyErrorCode.LOYALTY_TIER_UNKNOWN, "Choose an active tier.");
    }
    if (until != null && !until.isAfter(program.now())) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_OVERRIDE_END_PAST, "The end date must be in the future.");
    }
    UUID before = tierInForce(program, userId);
    member.overrideTier(tierId, until);
    members.saveAndFlush(member);
    tierChanges.recordChange(
        member.getId(),
        before,
        tierId,
        TierChange.Reason.OVERRIDE_SET.name(),
        blankToNull(note),
        staffId);
    audit("LOYALTY_TIER_OVERRIDE_SET", member);
    return member(userId);
  }

  /**
   * Clears the tier staff set for a member, so they are back in the tier their points reach.
   * Clearing a member with no override changes nothing.
   *
   * @param userId the user who is the member
   * @param precondition the version the caller read
   * @param note why, or {@code null}
   * @param staffId the member of staff clearing it
   * @throws DomainException {@code LOYALTY_MEMBER_NOT_FOUND} or {@code PRECONDITION_FAILED}
   */
  @Transactional
  public void clearTierOverride(UUID userId, IfMatch precondition, String note, UUID staffId) {
    LoyaltyMember member = load(userId);
    precondition.check(member.getVersion());
    Program program = reads.program();
    UUID before = tierInForce(program, userId);
    if (!member.clearTierOverride()) {
      return;
    }
    members.saveAndFlush(member);
    tierChanges.recordChange(
        member.getId(),
        before,
        tierInForce(program, userId),
        TierChange.Reason.OVERRIDE_CLEARED.name(),
        blankToNull(note),
        staffId);
    audit("LOYALTY_TIER_OVERRIDE_CLEARED", member);
  }

  private static MemberSearch search(
      Program program, MemberFilter filter, MemberSort sort, boolean descending) {
    check(filter);
    return new MemberSearch(
        LoyaltyLedgerReports.pattern(filter.search()),
        filter.tierId(),
        filter.withoutTier(),
        filter.hasBalance(),
        program.terms().tiersEnabled(),
        program.now(),
        sort,
        descending);
  }

  private static void check(MemberFilter filter) {
    if (filter.tierId() != null && filter.withoutTier()) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_INVALID_FILTER, "Ask for a tier or for no tier, not both.");
    }
  }

  private UUID tierInForce(Program program, UUID userId) {
    Tier tier = reads.standing(program, userId).tier();
    return tier == null ? null : tier.id();
  }

  private static Instant expiresAt(ProgramTerms terms, MemberListing row) {
    if (row.balance() == 0) {
      return null;
    }
    Instant clock = row.lastActivityAt() == null ? row.joinedAt() : row.lastActivityAt();
    return terms.expiresAt(clock).orElse(null);
  }

  private MemberIdentity identity(UUID userId) {
    return directory.findByUserId(userId).orElseThrow(() -> notMember(userId));
  }

  private LoyaltyMember load(UUID userId) {
    return members.findByUserId(userId).orElseThrow(() -> notMember(userId));
  }

  private static DomainException notMember(UUID userId) {
    return new DomainException(
        LoyaltyErrorCode.LOYALTY_MEMBER_NOT_FOUND,
        "User %s is not a loyalty member.".formatted(userId));
  }

  private static String blankToNull(String text) {
    return text == null || text.isBlank() ? null : text.strip();
  }

  private void audit(String action, LoyaltyMember member) {
    events.publishEvent(
        new AuditEvent(
            action, AuditEvent.Outcome.SUCCESS, null, TARGET, member.getId().toString()));
  }

  /**
   * What members to list.
   *
   * @param search part of the name or email, or {@code null}
   * @param tierId only members in this tier, or {@code null}
   * @param withoutTier only members with no tier
   * @param hasBalance only members with points ({@code true}) or none ({@code false}), or {@code
   *     null} for both
   */
  public record MemberFilter(String search, UUID tierId, boolean withoutTier, Boolean hasBalance) {}

  /**
   * Where a page of members ended.
   *
   * @param value the last member's sort value, as {@link MemberSort#parse} reads it
   * @param memberId the last member
   */
  public record MemberPosition(Object value, UUID memberId) {}

  /**
   * One page of members.
   *
   * @param members the members
   * @param next where the page ended, or {@code null} on the last page
   */
  public record MemberPage(List<MemberSummary> members, MemberPosition next) {

    /** Copies the members. */
    public MemberPage {
      members = List.copyOf(members);
    }
  }

  /**
   * A member in the list.
   *
   * @param member the member's row
   * @param expiresAt when their balance expires without more activity, or {@code null}
   */
  public record MemberSummary(MemberListing member, Instant expiresAt) {}

  /**
   * A member's page.
   *
   * @param userId the user who is the member
   * @param name their name
   * @param email their email
   * @param accountActive whether their account can sign in; false once it is disabled
   * @param standing their points, tier and progress as they see them
   * @param tierOverride the tier staff set, or {@code null}
   * @param rewardsRedeemed the rewards they redeemed, not counting those given back
   * @param tierChanges their latest tier changes, newest first
   * @param version the version a change must name in {@code If-Match}
   */
  public record MemberDetail(
      UUID userId,
      String name,
      String email,
      boolean accountActive,
      MemberView standing,
      TierOverride tierOverride,
      long rewardsRedeemed,
      List<TierChange> tierChanges,
      long version) {

    /** Copies the changes. */
    public MemberDetail {
      tierChanges = List.copyOf(tierChanges);
    }
  }

  /**
   * The tier staff set for a member.
   *
   * @param tierId the tier
   * @param tierName its name, or {@code null} if it no longer exists
   * @param until when it ends, or {@code null} for until cleared
   * @param inForce whether it decides the member's tier now: not ended, and the tier is switched
   *     on, not archived, and tiers are on
   */
  public record TierOverride(UUID tierId, String tierName, Instant until, boolean inForce) {}

  /**
   * A manual adjustment.
   *
   * @param points the points to add (positive) or remove (negative), never zero
   * @param reason what the member is told, 1 to 255 characters
   * @param internalNote what only staff see, up to 1000 characters, or {@code null}
   */
  public record Adjustment(int points, String reason, String internalNote) {}

  /**
   * The ledger row an adjustment posted.
   *
   * @param id the row
   * @param points the points added or removed
   * @param balanceAfter the balance it left
   * @param reason what the member is told
   * @param internalNote what only staff see, or {@code null}
   * @param createdAt when it was posted
   */
  public record Adjusted(
      UUID id,
      int points,
      int balanceAfter,
      String reason,
      String internalNote,
      Instant createdAt) {}
}

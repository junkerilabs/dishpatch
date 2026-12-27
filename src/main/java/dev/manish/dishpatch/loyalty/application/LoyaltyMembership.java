package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.application.ProgramReads.Program;
import dev.manish.dishpatch.loyalty.application.ProgramReads.Standing;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LoyaltyCampaign;
import dev.manish.dishpatch.loyalty.domain.LoyaltyMember;
import dev.manish.dishpatch.loyalty.domain.LoyaltyReward;
import dev.manish.dishpatch.loyalty.domain.LoyaltyTier;
import dev.manish.dishpatch.loyalty.domain.ProgramTerms;
import dev.manish.dishpatch.loyalty.domain.Reward;
import dev.manish.dishpatch.loyalty.domain.Tier;
import dev.manish.dishpatch.loyalty.infrastructure.LedgerEntryRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyCampaignRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyMemberRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyRewardRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.MonthDay;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Window;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * A signed-in customer's own side of the program (KAN-125): their points, tier and progress, their
 * history, the rewards they can buy, and joining or leaving.
 *
 * <p>Membership starts by itself on a customer's first earn or redemption. Leaving opts them out:
 * they keep their balance and history but earn and redeem nothing until they join again. A customer
 * may also join, or leave, before they ever earn; both make their member row then. Joining and
 * leaving are audited.
 */
@Service
public class LoyaltyMembership {

  private static final String TARGET = "loyalty_member";
  private static final int VALUE_SCALE = 2;
  private static final Sort NEWEST_FIRST =
      Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.DESC, "id"));

  private final ProgramReads reads;
  private final LoyaltyLedger ledger;
  private final LoyaltyMemberRepository members;
  private final LedgerEntryRepository entries;
  private final LoyaltyRewardRepository rewards;
  private final LoyaltyCampaignRepository campaigns;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param reads loads the program, the customer's standing and the catalog
   * @param ledger makes a customer a member
   * @param members finds the customer's member row
   * @param entries reads the member's history
   * @param rewards names the rewards in the history
   * @param campaigns names the campaigns in the history
   * @param events records joining and leaving in the audit log
   * @param clock the time of leaving
   */
  public LoyaltyMembership(
      ProgramReads reads,
      LoyaltyLedger ledger,
      LoyaltyMemberRepository members,
      LedgerEntryRepository entries,
      LoyaltyRewardRepository rewards,
      LoyaltyCampaignRepository campaigns,
      ApplicationEventPublisher events,
      Clock clock) {
    this.reads = reads;
    this.ledger = ledger;
    this.members = members;
    this.entries = entries;
    this.rewards = rewards;
    this.campaigns = campaigns;
    this.events = events;
    this.clock = clock;
  }

  /**
   * The customer's points, tier and progress.
   *
   * @param userId the signed-in customer
   * @return their standing; zeros for a customer who never earned
   */
  @Transactional(readOnly = true)
  public MemberView me(UUID userId) {
    Program program = reads.program();
    return view(program, reads.standing(program, userId));
  }

  /**
   * Joins the program, or joins again after leaving. Joining twice changes nothing; a first join
   * and a join after leaving are audited.
   *
   * @param userId the signed-in customer
   * @return their standing after joining
   * @throws DomainException with {@code LOYALTY_MEMBER_NOT_FOUND} when the tenant has no such user
   */
  @Transactional
  public MemberView join(UUID userId) {
    boolean firstTime = members.findByUserId(userId).isEmpty();
    LoyaltyMember member = ledger.memberFor(userId);
    if (member.rejoin() || firstTime) {
      audit("LOYALTY_MEMBER_JOINED", member);
    }
    return me(userId);
  }

  /**
   * Sets the customer's birthday for birthday campaigns, making them a member if they are not one
   * yet. A campaign pays its bonus at most once a calendar year, and not on the day the birthday is
   * set (KAN-132).
   *
   * @param userId the signed-in customer
   * @param birthday the month and day
   * @return their standing with the birthday
   * @throws DomainException with {@code LOYALTY_MEMBER_NOT_FOUND} when the tenant has no such user
   */
  @Transactional
  public MemberView setBirthday(UUID userId, MonthDay birthday) {
    boolean firstTime = members.findByUserId(userId).isEmpty();
    LoyaltyMember member = ledger.memberFor(userId);
    if (firstTime) {
      audit("LOYALTY_MEMBER_JOINED", member);
    }
    if (member.setBirthday(birthday, clock.instant())) {
      audit("LOYALTY_MEMBER_BIRTHDAY_SET", member);
    }
    return me(userId);
  }

  /**
   * Leaves the program: the balance and history stay, but nothing is earned or redeemed until the
   * customer joins again. Leaving twice changes nothing.
   *
   * @param userId the signed-in customer
   * @return their standing after leaving
   * @throws DomainException with {@code LOYALTY_MEMBER_NOT_FOUND} when the tenant has no such user
   */
  @Transactional
  public MemberView leave(UUID userId) {
    LoyaltyMember member = ledger.memberFor(userId);
    if (member.leave(clock.instant())) {
      audit("LOYALTY_MEMBER_LEFT", member);
    }
    return me(userId);
  }

  /**
   * One page of the customer's history, newest first. Staff notes and who made a change are never
   * shown.
   *
   * @param userId the signed-in customer
   * @param types the types to include; empty for every type
   * @param after the last row of the previous page, or {@code null} for the first page
   * @param size the most rows on the page
   * @return the page; empty for a customer who never earned
   */
  @Transactional(readOnly = true)
  public HistoryPage history(
      UUID userId, Set<LedgerEntry.Type> types, LedgerPosition after, int size) {
    LoyaltyMember member = members.findByUserId(userId).orElse(null);
    if (member == null) {
      return new HistoryPage(List.of(), null);
    }
    ScrollPosition position =
        after == null
            ? ScrollPosition.keyset()
            : ScrollPosition.forward(Map.of("createdAt", after.createdAt(), "id", after.id()));
    Window<LedgerEntry> window =
        entries.findByMemberIdAndEntryTypeIn(
            member.getId(),
            types.isEmpty() ? EnumSet.allOf(LedgerEntry.Type.class) : types,
            position,
            NEWEST_FIRST,
            Limit.of(size));
    List<LedgerEntry> rows = window.getContent();
    Map<UUID, String> rewardNames = rewardNames(rows);
    Map<UUID, String> campaignNames = campaignNames(rows);
    List<HistoryEntry> page =
        rows.stream()
            .map(row ->
                new HistoryEntry(
                    row.getId(),
                    row.getType(),
                    row.getPoints(),
                    row.getBalanceAfter(),
                    row.getReason().orElse(null),
                    row.getOrderId().orElse(null),
                    row.getCampaignId().orElse(null),
                    row.getCampaignId().map(campaignNames::get).orElse(null),
                    row.getRewardId().orElse(null),
                    row.getRewardId().map(rewardNames::get).orElse(null),
                    row.getCreatedAt()))
            .toList();
    LedgerPosition next =
        window.hasNext() && !rows.isEmpty()
            ? new LedgerPosition(rows.getLast().getCreatedAt(), rows.getLast().getId())
            : null;
    return new HistoryPage(page, next);
  }

  /**
   * The rewards the customer can see, with whether each is unlocked for them. Rewards switched off,
   * outside their dates, sold out, or offered only at other locations than the one asked for are
   * left out. Without a location, a reward offered at some locations only is listed (legacy hid
   * it).
   *
   * @param userId the signed-in customer
   * @param locationId the location they order from, or {@code null}
   * @return the catalog; empty while the program is off there or the customer has left
   */
  @Transactional(readOnly = true)
  public MemberRewards rewards(UUID userId, UUID locationId) {
    Program program = reads.program();
    Standing standing = reads.standing(program, userId);
    boolean enabled =
        locationId == null ? program.settings().isEnabled() : program.settings().runsAt(locationId);
    Status status = status(standing);
    if (!enabled || status == Status.LEFT) {
      return new MemberRewards(enabled, status, standing.balance(), List.of());
    }
    List<MemberReward> catalog =
        reads.rewards(program, standing, locationId).stream()
            .filter(reward -> !reward.hidden())
            .map(reward -> {
              LoyaltyReward.Details details = reward.details();
              Tier minTier = program.tier(details.minTierId());
              return new MemberReward(
                  reward.reward().id(),
                  details,
                  minTier == null ? null : minTier.name(),
                  locationId == null && !details.locationIds().isEmpty(),
                  reward.refusal() == null,
                  reward.refusal(),
                  Math.max(details.pointsCost() - standing.balance(), 0));
            })
            .toList();
    return new MemberRewards(true, status, standing.balance(), catalog);
  }

  private MemberView view(Program program, Standing standing) {
    ProgramTerms terms = program.terms();
    LoyaltyMember member = standing.member();
    int balance = standing.balance();
    Instant expiresAt =
        member == null || balance == 0
            ? null
            : terms
                .expiresAt(member.getLastActivityAt().orElse(member.getCreatedAt()))
                .orElse(null);
    Optional<MonthDay> birthday = member == null ? Optional.empty() : member.getBirthday();
    Tier tier = standing.tier();
    MemberTier memberTier =
        tier == null
            ? null
            : new MemberTier(
                tier.id(),
                tier.name(),
                tier.earnMultiplier(),
                benefits(program.tierRows(), tier.id()));
    NextTier next =
        terms.tiersEnabled()
            ? Tier.nextAfter(program.tiers().values(), standing.qualifyingPoints())
                .map(t ->
                    new NextTier(
                        t.id(),
                        t.name(),
                        t.minPoints(),
                        t.minPoints() - standing.qualifyingPoints()))
                .orElse(null)
            : null;
    return new MemberView(
        program.settings().isEnabled(),
        status(standing),
        member == null ? null : member.getCreatedAt(),
        member == null ? null : member.getLeftAt().orElse(null),
        balance,
        terms.pointsDiscountEnabled() ? terms.valueOf(terms.usable(balance), VALUE_SCALE) : null,
        member == null ? 0 : member.getPointsOwed(),
        member == null ? 0 : member.getLifetimePoints(),
        member == null ? null : member.getLastActivityAt().orElse(null),
        expiresAt,
        memberTier,
        standing.overridden() ? member.getTierOverrideUntil().orElse(null) : null,
        standing.qualifyingPoints(),
        next,
        birthday.map(MonthDay::getMonthValue).orElse(null),
        birthday.map(MonthDay::getDayOfMonth).orElse(null));
  }

  private static Status status(Standing standing) {
    if (standing.member() == null) {
      return Status.NOT_JOINED;
    }
    return standing.left() ? Status.LEFT : Status.JOINED;
  }

  private static String benefits(List<LoyaltyTier> tiers, UUID tierId) {
    return tiers.stream()
        .filter(tier -> tier.getId().equals(tierId))
        .findFirst()
        .flatMap(LoyaltyTier::getBenefits)
        .orElse(null);
  }

  private Map<UUID, String> rewardNames(List<LedgerEntry> rows) {
    Set<UUID> ids = linked(rows, LedgerEntry::getRewardId);
    return ids.isEmpty()
        ? Map.of()
        : rewards.findByIdIn(ids).stream()
            .collect(
                Collectors.toUnmodifiableMap(
                    LoyaltyReward::getId, reward -> reward.details().name()));
  }

  private Map<UUID, String> campaignNames(List<LedgerEntry> rows) {
    Set<UUID> ids = linked(rows, LedgerEntry::getCampaignId);
    return ids.isEmpty()
        ? Map.of()
        : campaigns.findByIdIn(ids).stream()
            .collect(
                Collectors.toUnmodifiableMap(
                    LoyaltyCampaign::getId, campaign -> campaign.details().name()));
  }

  private static Set<UUID> linked(
      List<LedgerEntry> rows, Function<LedgerEntry, Optional<UUID>> link) {
    return rows.stream()
        .map(link)
        .flatMap(Optional::stream)
        .collect(Collectors.toUnmodifiableSet());
  }

  private void audit(String action, LoyaltyMember member) {
    events.publishEvent(
        new AuditEvent(
            action, AuditEvent.Outcome.SUCCESS, null, TARGET, member.getId().toString()));
  }

  /** Where a customer stands in the program. */
  public enum Status {
    /** Never earned, redeemed or joined; they become a member on their first earn. */
    NOT_JOINED,
    /** In the program. */
    JOINED,
    /** Opted out: the balance and history are kept, but nothing is earned or redeemed. */
    LEFT
  }

  /**
   * The customer's standing.
   *
   * @param programEnabled whether the program is on
   * @param status where they stand
   * @param joinedAt when they became a member, or {@code null}
   * @param leftAt when they opted out, or {@code null} while in the program
   * @param balance the points they can spend
   * @param balanceValue what they can take off an order now, two places: whole blocks only, zero
   *     while that is under the minimum (KAN-342); {@code null} when paying with points is off
   * @param pointsOwed the points they owe because a refund took back points they had already spent
   *     (BR-015); their next earnings pay these back first
   * @param lifetimePoints the points earned all time, less reversed earns
   * @param lastActivityAt their last earn, bonus, redemption or adjustment, or {@code null}
   * @param expiresAt when the whole balance expires without more activity, or {@code null} when
   *     points do not expire or the balance is zero
   * @param tier their tier in force, or {@code null}
   * @param tierOverrideUntil when a tier staff set ends, or {@code null} when none is in force or
   *     it lasts until cleared
   * @param qualifyingPoints the points in the tier window that count toward a tier
   * @param nextTier the next tier their points can reach, or {@code null} at the top or while tiers
   *     are off
   * @param birthMonth the month of their birthday, 1 to 12, or {@code null} when not given
   * @param birthDay the day of the month of their birthday, or {@code null} when not given
   */
  public record MemberView(
      boolean programEnabled,
      Status status,
      Instant joinedAt,
      Instant leftAt,
      int balance,
      @Schema(
              description =
                  "What the balance can take off an order now, two places. Only whole blocks of"
                      + " points count, as at checkout, and it is zero while the balance is under"
                      + " the fewest points one order may use. An order's own limit can allow less;"
                      + " its quote says how much. Absent when paying with points is off")
          BigDecimal balanceValue,
      int pointsOwed,
      int lifetimePoints,
      Instant lastActivityAt,
      Instant expiresAt,
      MemberTier tier,
      Instant tierOverrideUntil,
      int qualifyingPoints,
      NextTier nextTier,
      Integer birthMonth,
      Integer birthDay) {}

  /**
   * A member's tier in force.
   *
   * @param id the tier
   * @param name what members see
   * @param earnMultiplier what it multiplies an order's points by
   * @param benefits what members are told they get, or {@code null}
   */
  public record MemberTier(UUID id, String name, BigDecimal earnMultiplier, String benefits) {}

  /**
   * The next tier to reach.
   *
   * @param id the tier
   * @param name what members see
   * @param minPoints the qualifying points that reach it
   * @param pointsNeeded the qualifying points still needed
   */
  public record NextTier(UUID id, String name, int minPoints, int pointsNeeded) {}

  /**
   * One page of history.
   *
   * @param entries the rows, newest first
   * @param next where the page ended, or {@code null} on the last page
   */
  public record HistoryPage(List<HistoryEntry> entries, LedgerPosition next) {

    /** Copies the rows. */
    public HistoryPage {
      entries = List.copyOf(entries);
    }
  }

  /**
   * One row of a member's history, without staff notes or who made it.
   *
   * @param id the row
   * @param type the kind of change
   * @param points the points gained or lost
   * @param balanceAfter the balance it left
   * @param reason what the member is told, or {@code null}
   * @param orderId the order, or {@code null}
   * @param campaignId the campaign that paid a bonus, or {@code null}
   * @param campaignName that campaign's name, or {@code null}
   * @param rewardId the reward bought, or {@code null}
   * @param rewardName that reward's name, or {@code null}
   * @param createdAt when it happened
   */
  public record HistoryEntry(
      UUID id,
      LedgerEntry.Type type,
      int points,
      int balanceAfter,
      String reason,
      UUID orderId,
      UUID campaignId,
      String campaignName,
      UUID rewardId,
      String rewardName,
      Instant createdAt) {}

  /**
   * The catalog as a customer sees it.
   *
   * @param programEnabled whether the program is on, at the location asked for if any
   * @param status where the customer stands
   * @param balance their points
   * @param rewards the rewards, in display order
   */
  public record MemberRewards(
      boolean programEnabled, Status status, int balance, List<MemberReward> rewards) {

    /** Copies the rewards. */
    public MemberRewards {
      rewards = List.copyOf(rewards);
    }
  }

  /**
   * A reward with whether the customer may buy it now.
   *
   * @param id the reward
   * @param details what it is and when it is offered
   * @param minTierName the name of the tier it needs, or {@code null}
   * @param limitedToSomeLocations whether no location was asked for and it is offered at some
   *     locations only
   * @param unlocked whether the customer may buy it now
   * @param reason why not, or {@code null} when unlocked
   * @param pointsNeeded the points the customer still needs for it; zero when they have enough
   */
  public record MemberReward(
      UUID id,
      LoyaltyReward.Details details,
      String minTierName,
      boolean limitedToSomeLocations,
      boolean unlocked,
      Reward.Refusal reason,
      int pointsNeeded) {}
}

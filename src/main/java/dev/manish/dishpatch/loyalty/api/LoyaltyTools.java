package dev.manish.dishpatch.loyalty.api;

import dev.manish.dishpatch.loyalty.application.LedgerPosition;
import dev.manish.dishpatch.loyalty.application.LoyaltyLedgerReports;
import dev.manish.dishpatch.loyalty.application.LoyaltyLedgerReports.RedemptionFilter;
import dev.manish.dishpatch.loyalty.application.LoyaltyLedgerReports.RedemptionPage;
import dev.manish.dishpatch.loyalty.application.LoyaltyProgramSettings;
import dev.manish.dishpatch.loyalty.application.LoyaltyRewards;
import dev.manish.dishpatch.loyalty.application.LoyaltyRewards.RewardFilter;
import dev.manish.dishpatch.loyalty.application.LoyaltyRewards.RewardView;
import dev.manish.dishpatch.loyalty.application.LoyaltyStats;
import dev.manish.dishpatch.loyalty.application.LoyaltyStats.ProgramStats;
import dev.manish.dishpatch.loyalty.application.LoyaltyTiers;
import dev.manish.dishpatch.loyalty.application.LoyaltyTiers.TierView;
import dev.manish.dishpatch.loyalty.domain.Redemption;
import dev.manish.dishpatch.loyalty.domain.Reward;
import dev.manish.dishpatch.shared.mcp.RestaurantDefaults;
import dev.manish.dishpatch.shared.mcp.RestaurantDefaults.Defaults;
import dev.manish.dishpatch.shared.mcp.ToolCaller;
import dev.manish.dishpatch.shared.mcp.ToolCursor;
import dev.manish.dishpatch.shared.mcp.ToolPeriod;
import dev.manish.dishpatch.shared.mcp.ToolText;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.TimeIdCursor;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

/** What a chat assistant may ask about the rewards program (KAN-398), which all locations share. */
@Component
public class LoyaltyTools {

  private static final int PAGE_SIZE = 20;
  private static final int DEFAULT_DAYS = 30;
  private static final int MOST_NAMES = 1000;
  private static final String NO_TIER = "no tier";
  private static final String GONE = "a reward that no longer exists";

  private final ToolCaller caller;
  private final RestaurantDefaults defaults;
  private final LoyaltyStats stats;
  private final LoyaltyProgramSettings settings;
  private final LoyaltyTiers tiers;
  private final LoyaltyRewards rewards;
  private final LoyaltyLedgerReports ledger;
  private final Clock clock;

  /**
   * Creates the tools.
   *
   * @param caller whom they answer
   * @param defaults the restaurant's time zone and currency
   * @param stats the program's figures
   * @param settings whether the program is on
   * @param tiers names the tiers
   * @param rewards names the rewards
   * @param ledger reads what was redeemed
   * @param clock decides today
   */
  LoyaltyTools(
      ToolCaller caller,
      RestaurantDefaults defaults,
      LoyaltyStats stats,
      LoyaltyProgramSettings settings,
      LoyaltyTiers tiers,
      LoyaltyRewards rewards,
      LoyaltyLedgerReports ledger,
      Clock clock) {
    this.caller = caller;
    this.defaults = defaults;
    this.stats = stats;
    this.settings = settings;
    this.tiers = tiers;
    this.rewards = rewards;
    this.ledger = ledger;
    this.clock = clock;
  }

  /**
   * How the program does.
   *
   * @param from the first day
   * @param to the last day
   * @return its figures
   */
  @McpTool(
      name = "dishpatch_get_loyalty_stats",
      title = "Rewards program",
      description =
          "Tells how the rewards program does over a range of days: points given and used, active"
              + " members, the rewards used most, and as of now the points members still hold and"
              + " how many members each tier has. The program is one for the whole restaurant, so"
              + " it can't be split by location.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Rewards program",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public ProgramAnswer getLoyaltyStats(
      @McpToolParam(
              required = false,
              description =
                  "The first day, such as 2026-03-01. Leave it out for the 30 days up to the last.")
          @Nullable LocalDate from,
      @McpToolParam(
              required = false,
              description =
                  "The last day, at most 366 days after the first. Leave it out for today.")
          @Nullable LocalDate to) {
    Defaults restaurant = defaults.of(caller.person());
    LocalDate last =
        Objects.requireNonNullElseGet(
            to, () -> LocalDate.now(clock.withZone(restaurant.timeZone())));
    LocalDate first = Objects.requireNonNullElseGet(from, () -> last.minusDays(DEFAULT_DAYS - 1L));
    ProgramStats figures = stats.report(first, last, restaurant.timeZone().getId());
    Map<UUID, String> tierNames =
        tiers.list(true, PageRequest.of(0, MOST_NAMES)).stream()
            .collect(Collectors.toMap(TierView::id, TierView::name));
    Map<UUID, String> rewardNames =
        rewards
            .list(
                new RewardFilter(
                    EnumSet.allOf(Reward.Status.class), EnumSet.noneOf(Reward.Type.class), null),
                PageRequest.of(0, MOST_NAMES))
            .stream()
            .collect(Collectors.toMap(RewardView::id, reward -> reward.details().name()));
    return new ProgramAnswer(
        settings.get().enabled(),
        "%s to %s".formatted(first, last),
        restaurant.timeZone().getId(),
        figures.issued(),
        figures.redeemed(),
        figures.reversed(),
        figures.expired(),
        figures.adjustedOut(),
        figures.activeMembers(),
        figures.topRewards().stream()
            .map(reward ->
                new RewardUse(
                    rewardNames.getOrDefault(reward.rewardId(), GONE),
                    reward.redemptions(),
                    reward.points()))
            .toList(),
        figures.membersWithPoints(),
        figures.outstandingPoints(),
        Optional.ofNullable(figures.outstandingValue())
            .map((BigDecimal value) -> ToolText.money(value, restaurant.currency()))
            .orElse(null),
        figures.tiers().stream()
            .map(tier ->
                new TierMembers(
                    tier.tierId() == null
                        ? NO_TIER
                        : tierNames.getOrDefault(tier.tierId(), NO_TIER),
                    tier.members()))
            .toList());
  }

  /**
   * What members used their points on.
   *
   * @param from the first day
   * @param to the last day
   * @param cursor where the page starts
   * @return the redemptions, newest first
   */
  @McpTool(
      name = "dishpatch_list_reward_redemptions",
      title = "Rewards used",
      description =
          "Lists the rewards and points that members used, newest first, twenty to a page:"
              + " who, which reward, how many points and when. Redemptions that were given back are"
              + " left out.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Rewards used",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public RedemptionsAnswer listRewardRedemptions(
      @McpToolParam(
              required = false,
              description =
                  "The first day, such as 2026-03-01. Leave out both days for every redemption.")
          @Nullable LocalDate from,
      @McpToolParam(required = false, description = "The last day.") @Nullable LocalDate to,
      @McpToolParam(
              required = false,
              description =
                  "The nextCursor of the previous answer, for the page after it. Keep the rest the"
                      + " same.")
          @Nullable String cursor) {
    StaffMember person = caller.person();
    ZoneId zone = defaults.of(person).timeZone();
    RedemptionPage page =
        ledger.redemptions(
            new RedemptionFilter(null, from, to, zone.getId(), null, null, null, false),
            ToolCursor.read(cursor, person)
                .map(end -> new LedgerPosition(end.at(), end.id()))
                .orElse(null),
            PAGE_SIZE);
    return new RedemptionsAnswer(
        ToolPeriod.of(from, to, List.of(zone)).text(),
        zone.getId(),
        page.redemptions().stream().map(redemption -> Used.of(redemption, zone)).toList(),
        page.next() == null
            ? null
            : ToolCursor.write(
                new TimeIdCursor(page.next().createdAt(), page.next().id()), person));
  }

  /**
   * How the program does.
   *
   * @param programOn whether guests earn and use points now
   * @param period the days the first figures are for
   * @param timeZone the zone these are counted in
   * @param pointsGiven points members earned in the period
   * @param pointsUsed points they used
   * @param pointsTakenBack points taken back with refunds and cancellations
   * @param pointsExpired points that ran out
   * @param pointsRemovedByStaff points staff took off
   * @param activeMembers members who earned or used points
   * @param mostUsedRewards the rewards used most
   * @param membersWithPointsNow members who hold points now
   * @param pointsHeldNow the points they hold
   * @param pointsHeldAreWorth what these take off orders; left out when points aren't money
   * @param membersByTierNow how many members each tier has now
   */
  public record ProgramAnswer(
      boolean programOn,
      String period,
      String timeZone,
      long pointsGiven,
      long pointsUsed,
      long pointsTakenBack,
      long pointsExpired,
      long pointsRemovedByStaff,
      long activeMembers,
      List<RewardUse> mostUsedRewards,
      long membersWithPointsNow,
      long pointsHeldNow,
      @Nullable String pointsHeldAreWorth,
      List<TierMembers> membersByTierNow) {}

  /**
   * How often a reward was used.
   *
   * @param reward its name
   * @param timesUsed how often
   * @param points what these cost in points
   */
  public record RewardUse(String reward, long timesUsed, long points) {}

  /**
   * A tier's members.
   *
   * @param tier its name, or that they have none
   * @param members how many
   */
  public record TierMembers(String tier, long members) {}

  /**
   * What members used.
   *
   * @param period the days asked about
   * @param timeZone the zone of the days and times
   * @param redemptions this page of them, newest first
   * @param nextCursor gets the next page; left out on the last
   */
  public record RedemptionsAnswer(
      String period, String timeZone, List<Used> redemptions, @Nullable String nextCursor) {}

  /**
   * One redemption.
   *
   * @param guestName the member
   * @param usedFor the reward, or that points paid a part of an order
   * @param points how many it took
   * @param at when
   */
  public record Used(String guestName, String usedFor, int points, String at) {

    static Used of(Redemption redemption, ZoneId zone) {
      return new Used(
          redemption.member().name(),
          redemption.kind() == Redemption.Kind.POINTS
              ? "points taken off an order"
              : Objects.requireNonNullElse(redemption.rewardName(), GONE),
          redemption.pointsSpent(),
          ToolText.time(redemption.createdAt(), zone));
    }
  }
}

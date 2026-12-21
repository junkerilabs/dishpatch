package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.domain.LoyaltySettings;
import dev.manish.dishpatch.loyalty.domain.ProgramTerms;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltySettingsRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyStatsQueries;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyStatsQueries.Day;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyStatsQueries.Outstanding;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyStatsQueries.Period;
import dev.manish.dishpatch.shared.error.DomainException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The program's numbers for staff (KAN-126): points issued, redeemed, reversed and expired in a
 * period of local days, active members, the points members hold now, the tier distribution and the
 * most redeemed rewards.
 *
 * <p>Days are counted in the time zone the caller names, so a restaurant in New York sees its own
 * days (legacy counted UTC days). The {@code to} date is inclusive (legacy dropped that day).
 */
@Service
public class LoyaltyStats {

  /** The longest period a report covers, so the daily series stays small. */
  static final int MAX_DAYS = 366;

  /** How many rewards the report ranks. */
  static final int TOP_REWARDS = 5;

  // One row per tier that is not archived, plus members with no tier.
  private static final int TIER_ROWS = LoyaltyTiers.MAX_TIERS + 1;

  private static final int RATE_SCALE = 3;

  private static final int VALUE_SCALE = 2;

  private final LoyaltyStatsQueries queries;
  private final LoyaltySettingsRepository settings;

  /**
   * Creates the service.
   *
   * @param queries the aggregate SQL
   * @param settings reads the block value that prices outstanding points
   */
  public LoyaltyStats(LoyaltyStatsQueries queries, LoyaltySettingsRepository settings) {
    this.queries = queries;
    this.settings = settings;
  }

  /**
   * The numbers for a period.
   *
   * @param from the first local day
   * @param to the last local day, inclusive
   * @param timeZone the IANA time zone the days are counted in
   * @return the numbers
   * @throws DomainException {@code LOYALTY_INVALID_PERIOD} when the zone is unknown, {@code to} is
   *     before {@code from}, or the period is longer than {@value #MAX_DAYS} days
   */
  @Transactional(readOnly = true)
  public ProgramStats report(LocalDate from, LocalDate to, String timeZone) {
    ZoneId zone = zone(timeZone);
    if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_INVALID_PERIOD,
          "The period must start on or before its end and cover at most %d days."
              .formatted(MAX_DAYS));
    }
    Period period;
    try {
      period =
          new Period(
              from.atStartOfDay(zone).toInstant(),
              to.plusDays(1).atStartOfDay(zone).toInstant(),
              zone);
    } catch (DateTimeException e) {
      // Days at the very end of the calendar have no next midnight to end the period on.
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_INVALID_PERIOD, "The period is outside the supported dates.");
    }
    List<Day> days = queries.daily(period);
    long issued = days.stream().mapToLong(Day::issued).sum();
    long redeemed = days.stream().mapToLong(Day::redeemed).sum();
    Outstanding outstanding = queries.outstanding();
    ProgramTerms terms =
        settings.findCurrent().map(LoyaltySettings::terms).orElse(ProgramTerms.DEFAULTS);
    return new ProgramStats(
        issued,
        redeemed,
        days.stream().mapToLong(Day::reversed).sum(),
        days.stream().mapToLong(Day::expired).sum(),
        days.stream().mapToLong(Day::adjustedOut).sum(),
        issued == 0
            ? null
            : BigDecimal.valueOf(redeemed)
                .divide(BigDecimal.valueOf(issued), RATE_SCALE, RoundingMode.HALF_UP),
        queries.activeMembers(period),
        outstanding.membersWithPoints(),
        outstanding.points(),
        terms.pointsDiscountEnabled() ? terms.valueOf(outstanding.points(), VALUE_SCALE) : null,
        days.stream()
            .map(day ->
                new DayPoints(
                    day.date(),
                    day.issued(),
                    day.redeemed(),
                    day.reversed(),
                    day.expired(),
                    day.adjustedOut()))
            .toList(),
        queries.tierDistribution(TIER_ROWS).stream()
            .map(tier -> new TierCount(tier.tierId(), tier.members()))
            .toList(),
        queries.topRewards(period, TOP_REWARDS).stream()
            .map(
                reward -> new RewardCount(reward.rewardId(), reward.redemptions(), reward.points()))
            .toList());
  }

  private static ZoneId zone(String timeZone) {
    try {
      return ZoneId.of(timeZone);
    } catch (DateTimeException e) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_INVALID_PERIOD, "Unknown time zone %s".formatted(timeZone));
    }
  }

  /**
   * The program's numbers for a period.
   *
   * @param issued points earned or given in the period
   * @param redeemed points spent in it, less those given back
   * @param reversed earned points taken back in it
   * @param expired points that expired in it
   * @param adjustedOut points staff removed in it
   * @param redemptionRate redeemed over issued, to three places; {@code null} when none were issued
   * @param activeMembers members who earned, were given or spent points in it
   * @param membersWithPoints members holding points now
   * @param outstandingPoints the points members hold now
   * @param outstandingValue what those points are worth at the block value, rounded down to two
   *     places; {@code null} when paying with points is off
   * @param days the points moved on each day that had any
   * @param tiers members who ever earned, by the tier their points reach now
   * @param topRewards the most redeemed rewards in the period
   */
  public record ProgramStats(
      long issued,
      long redeemed,
      long reversed,
      long expired,
      long adjustedOut,
      BigDecimal redemptionRate,
      long activeMembers,
      long membersWithPoints,
      long outstandingPoints,
      BigDecimal outstandingValue,
      List<DayPoints> days,
      List<TierCount> tiers,
      List<RewardCount> topRewards) {}

  /**
   * The points one local day moved.
   *
   * @param date the day
   * @param issued points earned or given
   * @param redeemed points spent, less those given back
   * @param reversed earned points taken back
   * @param expired points that expired
   * @param adjustedOut points staff removed
   */
  public record DayPoints(
      LocalDate date, long issued, long redeemed, long reversed, long expired, long adjustedOut) {}

  /**
   * How many members a tier's points reach.
   *
   * @param tierId the tier, or {@code null} for members with no tier
   * @param members the count
   */
  public record TierCount(UUID tierId, long members) {}

  /**
   * How often a reward was redeemed in the period.
   *
   * @param rewardId the reward
   * @param redemptions redemptions not given back
   * @param points the points they cost
   */
  public record RewardCount(UUID rewardId, long redemptions, long points) {}
}

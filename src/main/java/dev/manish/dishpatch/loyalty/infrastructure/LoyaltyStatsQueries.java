package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The program's numbers, worked out by aggregate SQL over the ledger and the members, so a report
 * never loads rows one by one.
 *
 * <p>Points issued are earns, every bonus and positive adjustments. Points redeemed are net of
 * redemptions given back. A member is active in a period when they earned, were given or spent
 * points in it; rows that only take points away (expiry, reversals) do not count, unlike legacy.
 */
@Component
public class LoyaltyStatsQueries {

  // Standard SQL apart from AT TIME ZONE, which buckets rows by the restaurant's calendar day.
  private static final String DAILY =
      """
      SELECT d.day,
             COALESCE(SUM(CASE WHEN d.entry_type IN
                 ('EARN', 'CAMPAIGN_BONUS', 'SIGNUP_BONUS', 'BIRTHDAY_BONUS')
                 OR (d.entry_type = 'ADJUSTMENT' AND d.points > 0) THEN d.points END), 0) AS issued,
             COALESCE(-SUM(CASE WHEN d.entry_type IN ('REDEEM', 'REDEEM_REVERSAL')
                 THEN d.points END), 0) AS redeemed,
             COALESCE(-SUM(CASE WHEN d.entry_type IN
                 ('EARN_REVERSAL', 'SIGNUP_BONUS_REVERSAL', 'OWED_RECOVERY')
                 THEN d.points END), 0) AS reversed,
             COALESCE(-SUM(CASE WHEN d.entry_type = 'EXPIRY' THEN d.points END), 0) AS expired,
             COALESCE(-SUM(CASE WHEN d.entry_type = 'ADJUSTMENT' AND d.points < 0
                 THEN d.points END), 0) AS adjusted_out
        FROM (SELECT CAST(created_at AT TIME ZONE :zone AS DATE) AS day, entry_type, points
                FROM loyalty_ledger_entries
               WHERE tenant_id = :tenantId AND created_at >= :start AND created_at < :end) d
       GROUP BY d.day
       ORDER BY d.day
      """;

  private static final String ACTIVE_MEMBERS =
      """
      SELECT COUNT(DISTINCT member_id)
        FROM loyalty_ledger_entries
       WHERE tenant_id = :tenantId AND created_at >= :start AND created_at < :end
         AND entry_type IN
             ('EARN', 'CAMPAIGN_BONUS', 'SIGNUP_BONUS', 'BIRTHDAY_BONUS', 'REDEEM', 'ADJUSTMENT')
         AND (entry_type <> 'ADJUSTMENT' OR points > 0)
      """;

  private static final String OUTSTANDING =
      """
      SELECT COUNT(*) FILTER (WHERE balance > 0) AS members_with_points,
             COALESCE(SUM(balance), 0) AS outstanding_points
        FROM loyalty_members
       WHERE tenant_id = :tenantId
      """;

  // Members who ever earned, by the tier their points reach; NULL for no tier.
  private static final String TIERS =
      """
      SELECT tier_id, COUNT(*) AS members
        FROM loyalty_members
       WHERE tenant_id = :tenantId AND lifetime_points > 0
       GROUP BY tier_id
       ORDER BY members DESC, tier_id NULLS FIRST
       LIMIT :limit
      """;

  // Redemptions that were given back are left out, so a refunded order does not count.
  private static final String TOP_REWARDS =
      """
      SELECT e.reward_id, COUNT(*) AS redemptions, -SUM(e.points) AS points
        FROM loyalty_ledger_entries e
       WHERE e.tenant_id = :tenantId AND e.created_at >= :start AND e.created_at < :end
         AND e.entry_type = 'REDEEM' AND e.reward_id IS NOT NULL
         AND NOT EXISTS (SELECT 1
                           FROM loyalty_ledger_entries r
                          WHERE r.tenant_id = e.tenant_id AND r.reverses_entry_id = e.id)
       GROUP BY e.reward_id
       ORDER BY redemptions DESC, e.reward_id
       LIMIT :limit
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the queries.
   *
   * @param jdbc SQL for the current tenant
   */
  public LoyaltyStatsQueries(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The points moved each local day of a period that had any.
   *
   * @param period the period
   * @return one row per day with points, by date
   */
  public List<Day> daily(Period period) {
    return jdbc.sql(DAILY)
        .param("zone", period.zone().getId())
        .param("start", utc(period.start()))
        .param("end", utc(period.end()))
        .query((row, number) ->
            new Day(
                row.getObject("day", LocalDate.class),
                row.getLong("issued"),
                row.getLong("redeemed"),
                row.getLong("reversed"),
                row.getLong("expired"),
                row.getLong("adjusted_out")))
        .list();
  }

  /**
   * How many members earned, were given or spent points in a period.
   *
   * @param period the period
   * @return the count
   */
  public long activeMembers(Period period) {
    return jdbc.sql(ACTIVE_MEMBERS)
        .param("start", utc(period.start()))
        .param("end", utc(period.end()))
        .query(Long.class)
        .single();
  }

  /**
   * The points members hold now, whatever the period.
   *
   * @return the members with points and the points they hold
   */
  public Outstanding outstanding() {
    return jdbc.sql(OUTSTANDING)
        .query((row, number) ->
            new Outstanding(row.getLong("members_with_points"), row.getLong("outstanding_points")))
        .single();
  }

  /**
   * How many members who ever earned each tier's points reach now.
   *
   * @param limit the most tiers to return
   * @return the counts, biggest first; a {@code null} tier counts members with no tier
   */
  public List<TierMembers> tierDistribution(int limit) {
    return jdbc.sql(TIERS)
        .param("limit", limit)
        .query((row, number) ->
            new TierMembers(row.getObject("tier_id", UUID.class), row.getLong("members")))
        .list();
  }

  /**
   * The rewards redeemed most often in a period, not counting redemptions given back.
   *
   * @param period the period
   * @param limit the most rewards to return
   * @return the rewards, most redeemed first
   */
  public List<RewardRedemptions> topRewards(Period period, int limit) {
    return jdbc.sql(TOP_REWARDS)
        .param("start", utc(period.start()))
        .param("end", utc(period.end()))
        .param("limit", limit)
        .query((row, number) ->
            new RewardRedemptions(
                row.getObject("reward_id", UUID.class),
                row.getLong("redemptions"),
                row.getLong("points")))
        .list();
  }

  private static OffsetDateTime utc(Instant instant) {
    return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  /**
   * A period of whole local days.
   *
   * @param start the first instant in it
   * @param end the first instant after it
   * @param zone the time zone its days are counted in
   */
  public record Period(Instant start, Instant end, ZoneId zone) {}

  /**
   * The points one local day moved.
   *
   * @param date the day
   * @param issued points earned or given
   * @param redeemed points spent, less those given back
   * @param reversed earned points taken back
   * @param expired points that expired
   * @param adjustedOut points removed by staff
   */
  public record Day(
      LocalDate date, long issued, long redeemed, long reversed, long expired, long adjustedOut) {}

  /**
   * The points members hold.
   *
   * @param membersWithPoints members whose balance is above zero
   * @param points the sum of every balance
   */
  public record Outstanding(long membersWithPoints, long points) {}

  /**
   * How many members a tier's points reach.
   *
   * @param tierId the tier, or {@code null} for no tier
   * @param members the count
   */
  public record TierMembers(UUID tierId, long members) {}

  /**
   * How often a reward was redeemed.
   *
   * @param rewardId the reward
   * @param redemptions redemptions not given back
   * @param points the points they cost
   */
  public record RewardRedemptions(UUID rewardId, long redemptions, long points) {}
}

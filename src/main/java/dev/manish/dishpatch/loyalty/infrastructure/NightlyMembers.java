package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The members the nightly loyalty job works on (KAN-132): balances due to expire, tier overrides
 * that have ended, and birthdays. Each list is read in batches by member id.
 */
@Component
public class NightlyMembers {

  // Candidates whose last activity is old enough, read with a few days to spare: adding calendar
  // months can move a date back up to three days at a month's end. The exact check, in calendar
  // months in UTC as ProgramTerms.expiresAt counts them, runs in lockExpiring, so the job expires a
  // balance exactly when the member's page says it expires.
  private static final String EXPIRING_PAGE =
      """
      SELECT id
        FROM loyalty_members
       WHERE tenant_id = :tenantId AND balance > 0
         AND COALESCE(last_activity_at, created_at) <= :latest
         AND id > :after
       ORDER BY id
       FETCH FIRST :limit ROWS ONLY
      """;

  private static final String EXPIRING_ONE =
      """
      SELECT balance, COALESCE(last_activity_at, created_at) AS activity
        FROM loyalty_members
       WHERE tenant_id = :tenantId AND id = :memberId AND balance > 0
         FOR UPDATE
      """;

  private static final int MONTH_END_SLACK_DAYS = 4;

  private static final String ENDED_OVERRIDES =
      """
      SELECT id
        FROM loyalty_members
       WHERE tenant_id = :tenantId AND tier_override_until <= :now AND id > :after
       ORDER BY id
       FETCH FIRST :limit ROWS ONLY
      """;

  private static final String ENDED_OVERRIDE_ONE =
      """
      SELECT id, tier_id, tier_override_id
        FROM loyalty_members
       WHERE tenant_id = :tenantId AND id = :memberId AND tier_override_until <= :now
         FOR UPDATE
      """;

  // The version moves too, so a staff change saved from an older read fails rather than writing the
  // ended override back.
  private static final String CLEAR_OVERRIDE =
      """
      UPDATE loyalty_members
         SET tier_override_id = NULL, tier_override_until = NULL, version = version + 1
       WHERE tenant_id = :tenantId AND id = :memberId AND tier_override_until <= :now
      """;

  // A February 29 birthday is kept on February 28 in other years; the caller passes that day as the
  // second pair, or today again.
  private static final String BIRTHDAYS =
      """
      SELECT id
        FROM loyalty_members
       WHERE tenant_id = :tenantId AND left_at IS NULL
         AND ((birth_month = :month AND birth_day = :day)
              OR (birth_month = :alsoMonth AND birth_day = :alsoDay))
         AND birthday_set_at <= :setBefore
         AND id > :after
       ORDER BY id
       FETCH FIRST :limit ROWS ONLY
      """;

  private static final UUID FIRST = new UUID(0, 0);

  private static final MonthDay LEAP_DAY = MonthDay.of(2, 29);

  private final TenantJdbc jdbc;

  /**
   * Creates the helper.
   *
   * @param jdbc SQL for the current tenant
   */
  public NightlyMembers(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Members whose whole balance may have expired: they have points and no activity in about the
   * expiry period. {@link #lockExpiring} makes the exact check.
   *
   * @param after the last member of the previous batch, or {@code null} to start
   * @param now the time of the run
   * @param months the expiry period
   * @param limit the most to return
   * @return the members, by id
   */
  public List<UUID> expiring(UUID after, Instant now, int months, int limit) {
    return jdbc.sql(EXPIRING_PAGE)
        .param("latest", utc(now).minusMonths(months).plusDays(MONTH_END_SLACK_DAYS))
        .param("after", after == null ? FIRST : after)
        .param("limit", limit)
        .query((row, number) -> row.getObject("id", UUID.class))
        .list();
  }

  /**
   * Locks a member until the transaction ends and reads the balance to expire, checked again so
   * that activity since the batch was read keeps the points.
   *
   * @param memberId the member
   * @param now the time of the run
   * @param months the expiry period
   * @return the balance to expire, or empty when nothing is due any more
   */
  public OptionalInt lockExpiring(UUID memberId, Instant now, int months) {
    return jdbc.sql(EXPIRING_ONE)
        .param("memberId", memberId)
        .query((row, number) ->
            new Balance(row.getInt("balance"), row.getObject("activity", OffsetDateTime.class)))
        .optional()
        .filter(balance ->
            !balance
                .activity()
                .withOffsetSameInstant(ZoneOffset.UTC)
                .plusMonths(months)
                .toInstant()
                .isAfter(now))
        .map(balance -> OptionalInt.of(balance.points()))
        .orElseGet(OptionalInt::empty);
  }

  /**
   * Members whose tier override has ended. {@link #lockEndedOverride} reads each one again under a
   * lock before it is cleared.
   *
   * @param after the last member of the previous batch, or {@code null} to start
   * @param now the time of the run
   * @param limit the most to return
   * @return the members, by id
   */
  public List<UUID> endedOverrides(UUID after, Instant now, int limit) {
    return jdbc.sql(ENDED_OVERRIDES)
        .param("now", utc(now))
        .param("after", after == null ? FIRST : after)
        .param("limit", limit)
        .query(UUID.class)
        .list();
  }

  /**
   * Locks a member whose tier override has ended and reads their tier and override, so the change
   * recorded is the one the clear makes.
   *
   * @param memberId the member
   * @param now the time of the run
   * @return the ended override, or empty when staff changed it since the member was listed
   */
  public Optional<EndedOverride> lockEndedOverride(UUID memberId, Instant now) {
    return jdbc.sql(ENDED_OVERRIDE_ONE)
        .param("memberId", memberId)
        .param("now", utc(now))
        .query(NightlyMembers::endedOverride)
        .optional();
  }

  /**
   * Clears a member's ended tier override.
   *
   * @param memberId the member
   * @param now the time of the run
   * @return true when it was cleared; false when staff changed it since it was read
   */
  public boolean clearEndedOverride(UUID memberId, Instant now) {
    return jdbc.sql(CLEAR_OVERRIDE).param("memberId", memberId).param("now", utc(now)).update()
        == 1;
  }

  /**
   * Members in the program whose birthday is a day, February 29 birthdays on February 28 in years
   * without one. A birthday set after a time is left out.
   *
   * @param after the last member of the previous batch, or {@code null} to start
   * @param day the day
   * @param setBefore the latest time a counted birthday was set
   * @param limit the most to return
   * @return the members, by id
   */
  public List<UUID> birthdays(UUID after, LocalDate day, Instant setBefore, int limit) {
    MonthDay today = MonthDay.from(day);
    // MonthDay.atYear moves February 29 to February 28 in a year without one.
    MonthDay also = LEAP_DAY.atYear(day.getYear()).equals(day) ? LEAP_DAY : today;
    return jdbc.sql(BIRTHDAYS)
        .param("month", today.getMonthValue())
        .param("day", today.getDayOfMonth())
        .param("alsoMonth", also.getMonthValue())
        .param("alsoDay", also.getDayOfMonth())
        .param("setBefore", utc(setBefore))
        .param("after", after == null ? FIRST : after)
        .param("limit", limit)
        .query((row, number) -> row.getObject("id", UUID.class))
        .list();
  }

  private static EndedOverride endedOverride(ResultSet row, int number) throws SQLException {
    return new EndedOverride(
        row.getObject("id", UUID.class),
        row.getObject("tier_id", UUID.class),
        row.getObject("tier_override_id", UUID.class));
  }

  /** A member's balance and the time their points expire from. */
  private record Balance(int points, OffsetDateTime activity) {}

  private static OffsetDateTime utc(Instant time) {
    return OffsetDateTime.ofInstant(time, ZoneOffset.UTC);
  }

  /**
   * A member whose tier override has ended.
   *
   * @param memberId the member
   * @param tierId the tier their points reach, or {@code null}
   * @param overrideId the tier staff set
   */
  public record EndedOverride(UUID memberId, UUID tierId, UUID overrideId) {}
}

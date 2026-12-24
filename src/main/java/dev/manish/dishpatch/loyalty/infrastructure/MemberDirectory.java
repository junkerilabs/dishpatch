package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.MemberListing;
import dev.manish.dishpatch.loyalty.domain.MemberSort;
import dev.manish.dishpatch.loyalty.domain.TierChange;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.persistence.SqlFilters;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Reads members for staff (KAN-127, KAN-128): the member list and its export with each member's
 * name and email, one member's identity, their tier changes and how many rewards they redeemed.
 * Plain SQL for the current tenant. A member's name, email and whether their account is active come
 * from the identity module's published view, {@code identity_user_directory} (ADR 0002), so search
 * and sort stay in one query; a disabled account stays in the list, marked, since its points are
 * still owed.
 *
 * <p>The tier shown and filtered on is the tier in force as of the last tier refresh: a staff
 * override while it lasts and its tier can be reached, otherwise the tier the member's points
 * reached at the refresh, and none while tiers are off. One member's page works the tier out from
 * their points at the time of the read instead ({@code ProgramReads}).
 */
@Component
public class MemberDirectory {

  private static final String BY_USER =
      """
      SELECT m.id AS member_id, m.user_id, u.name, u.email, u.active
        FROM loyalty_members m
        JOIN identity_user_directory u ON u.tenant_id = m.tenant_id AND u.user_id = m.user_id
       WHERE m.tenant_id = :tenantId AND m.user_id = :userId
      """;

  private static final String TIER_CHANGES =
      """
      SELECT c.id, c.from_tier_id, f.name AS from_tier_name, c.to_tier_id, t.name AS to_tier_name,
             c.reason, c.note, c.created_by, u.name AS created_by_name, c.created_at
        FROM loyalty_tier_changes c
        LEFT JOIN loyalty_tiers f ON f.tenant_id = c.tenant_id AND f.id = c.from_tier_id
        LEFT JOIN loyalty_tiers t ON t.tenant_id = c.tenant_id AND t.id = c.to_tier_id
        LEFT JOIN identity_user_directory u ON u.tenant_id = c.tenant_id AND u.user_id = c.created_by
       WHERE c.tenant_id = :tenantId AND c.member_id = :memberId
       ORDER BY c.created_at DESC, c.id DESC
       FETCH FIRST :limit ROWS ONLY
      """;

  // A redemption given back has a row that reverses it, and is not counted.
  private static final String REWARDS_REDEEMED =
      """
      SELECT count(*)
        FROM loyalty_ledger_entries e
       WHERE e.tenant_id = :tenantId AND e.member_id = :memberId
         AND e.entry_type = 'REDEEM' AND e.reward_id IS NOT NULL
         AND NOT EXISTS (SELECT 1 FROM loyalty_ledger_entries x
                          WHERE x.tenant_id = e.tenant_id AND x.reverses_entry_id = e.id)
      """;

  private static final Map<MemberSort, String> SORT_COLUMNS =
      Map.of(
          MemberSort.BALANCE, "balance",
          MemberSort.LIFETIME_POINTS, "lifetime_points",
          MemberSort.LAST_ACTIVITY, "sort_activity",
          MemberSort.NAME, "sort_name",
          MemberSort.JOINED, "created_at");

  private static final String DESCENDING = "DESC";
  private static final String ASCENDING = "ASC";

  private final TenantJdbc jdbc;

  /**
   * Creates the reader.
   *
   * @param jdbc SQL for the current tenant
   */
  public MemberDirectory(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * One page of members, read by keyset in the order asked for, ending with the member's id.
   *
   * @param search the filters and order
   * @param after where the previous page ended, or {@code null} for the first page
   * @param limit the most rows to return
   * @return the members
   */
  public List<MemberListing> page(MemberSearch search, Keyset after, int limit) {
    return members(search, after, limit).query(MemberDirectory::member).list();
  }

  /**
   * Hands the members to a consumer one by one in the order asked for, for an export.
   *
   * @param search the filters and order
   * @param limit the most members
   * @param rows takes each member
   */
  public void eachMember(MemberSearch search, int limit, Consumer<MemberListing> rows) {
    members(search, null, limit)
        .withFetchSize(LedgerReports.EXPORT_FETCH_SIZE)
        .query((RowCallbackHandler) row -> rows.accept(member(row, 0)));
  }

  /**
   * The members among some users who have not left the program.
   *
   * @param userIds the users, at least one
   * @param tiersEnabled whether tiers are on; while off, no member has a tier
   * @param now the time a tier override is checked against
   * @return the members, in no order
   */
  @BoundedResult("at most one row per user asked for")
  public List<MemberListing> current(Collection<UUID> userIds, boolean tiersEnabled, Instant now) {
    SqlFilters filters = new SqlFilters();
    filters.add("x.user_id IN (:userIds) AND x.left_at IS NULL", Map.of("userIds", userIds));
    MemberSearch everyone =
        new MemberSearch(null, null, false, null, tiersEnabled, now, MemberSort.JOINED, true);
    return listing(everyone, filters, userIds.size()).query(MemberDirectory::member).list();
  }

  /**
   * A member's id, name and email.
   *
   * @param userId the user
   * @return the member, or empty when the user is not a member of the current tenant
   */
  public Optional<MemberIdentity> findByUserId(UUID userId) {
    return jdbc.sql(BY_USER)
        .param("userId", userId)
        .query((row, number) ->
            new MemberIdentity(
                row.getObject("member_id", UUID.class),
                row.getObject("user_id", UUID.class),
                row.getString("name"),
                row.getString("email"),
                row.getBoolean("active")))
        .optional();
  }

  /**
   * A member's latest tier changes, newest first.
   *
   * @param memberId the member
   * @param limit the most to return
   * @return the changes
   */
  public List<TierChange> tierChanges(UUID memberId, int limit) {
    return jdbc.sql(TIER_CHANGES)
        .param("memberId", memberId)
        .param("limit", limit)
        .query((row, number) ->
            new TierChange(
                row.getObject("id", UUID.class),
                row.getObject("from_tier_id", UUID.class),
                row.getString("from_tier_name"),
                row.getObject("to_tier_id", UUID.class),
                row.getString("to_tier_name"),
                TierChange.Reason.valueOf(row.getString("reason")),
                row.getString("note"),
                row.getObject("created_by", UUID.class),
                row.getString("created_by_name"),
                instant(row.getObject("created_at", OffsetDateTime.class))))
        .list();
  }

  /**
   * How many rewards a member redeemed, not counting redemptions given back.
   *
   * @param memberId the member
   * @return the count
   */
  public long rewardsRedeemed(UUID memberId) {
    return jdbc.sql(REWARDS_REDEEMED).param("memberId", memberId).query(Long.class).single();
  }

  /** The member query with the filters, the keyset and the order bound. */
  JdbcClient.StatementSpec members(MemberSearch search, Keyset after, int limit) {
    SqlFilters filters = new SqlFilters();
    filters.add(
        search.pattern(),
        "(x.sort_name LIKE :pattern ESCAPE '\\' OR x.email LIKE :pattern ESCAPE '\\')",
        "pattern");
    if (search.tierId() != null) {
      filters.add(search.tierId(), "x.tier_id = :tierId", "tierId");
    } else if (search.withoutTier()) {
      filters.add("x.tier_id IS NULL", Map.of());
    }
    if (search.hasBalance() != null) {
      filters.add(search.hasBalance() ? "x.balance > 0" : "x.balance = 0", Map.of());
    }
    if (after != null) {
      String column = SORT_COLUMNS.get(search.sort());
      Object value =
          after.value() instanceof Instant time
              ? OffsetDateTime.ofInstant(time, ZoneOffset.UTC)
              : after.value();
      filters.add(
          "(x.%s, x.member_id) %s (:afterValue, :afterId)"
              .formatted(column, search.descending() ? "<" : ">"),
          Map.of("afterValue", value, "afterId", after.memberId()));
    }
    return listing(search, filters, limit);
  }

  private JdbcClient.StatementSpec listing(MemberSearch search, SqlFilters filters, int limit) {
    String column = SORT_COLUMNS.get(search.sort());
    String direction = search.descending() ? DESCENDING : ASCENDING;
    // The inner query works out the tier in force and the sort values once, so the outer filters,
    // the keyset and the order name them by column.
    return jdbc.sql(
            """
            SELECT x.* FROM (
              SELECT m.id AS member_id, m.user_id, u.name, u.email, u.active, m.created_at,
                     m.balance, m.points_owed, m.lifetime_points, m.last_activity_at, m.left_at,
                     CASE WHEN :tiersEnabled THEN COALESCE(ot.id, rt.id) END AS tier_id,
                     CASE WHEN :tiersEnabled THEN COALESCE(ot.name, rt.name) END AS tier_name,
                     (:tiersEnabled AND ot.id IS NOT NULL) AS overridden,
                     lower(u.name) AS sort_name,
                     COALESCE(m.last_activity_at, :epoch) AS sort_activity
                FROM loyalty_members m
                JOIN identity_user_directory u ON u.tenant_id = m.tenant_id AND u.user_id = m.user_id
                LEFT JOIN loyalty_tiers rt
                  ON rt.tenant_id = m.tenant_id AND rt.id = m.tier_id
                 AND rt.active AND rt.archived_at IS NULL
                LEFT JOIN loyalty_tiers ot
                  ON ot.tenant_id = m.tenant_id AND ot.id = m.tier_override_id
                 AND ot.active AND ot.archived_at IS NULL
                 AND (m.tier_override_until IS NULL OR m.tier_override_until > :now)
               WHERE m.tenant_id = :tenantId
            ) x
             WHERE true%s
             ORDER BY x.%s %s, x.member_id %s
             FETCH FIRST :limit ROWS ONLY
            """
                .formatted(filters.where(), column, direction, direction))
        .params(filters.values())
        .param("tiersEnabled", search.tiersEnabled())
        .param("now", OffsetDateTime.ofInstant(search.now(), ZoneOffset.UTC))
        .param("epoch", OffsetDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC))
        .param("limit", limit);
  }

  /** Maps one row of the member query. */
  static MemberListing member(ResultSet row, int number) throws SQLException {
    return new MemberListing(
        row.getObject("member_id", UUID.class),
        row.getObject("user_id", UUID.class),
        row.getString("name"),
        row.getString("email"),
        row.getBoolean("active"),
        instant(row.getObject("created_at", OffsetDateTime.class)),
        row.getInt("balance"),
        row.getInt("points_owed"),
        row.getInt("lifetime_points"),
        instant(row.getObject("last_activity_at", OffsetDateTime.class)),
        instant(row.getObject("left_at", OffsetDateTime.class)),
        row.getObject("tier_id", UUID.class),
        row.getString("tier_name"),
        row.getBoolean("overridden"),
        row.getString("sort_name"));
  }

  private static Instant instant(OffsetDateTime time) {
    return time == null ? null : time.toInstant();
  }

  /**
   * What to find and how to order it.
   *
   * @param pattern a {@code LIKE} pattern for the lower-case name or email, with {@code \}
   *     escaping, or {@code null} for every member
   * @param tierId only members whose tier in force is this one, or {@code null}
   * @param withoutTier only members with no tier in force; ignored when a tier is given
   * @param hasBalance only members with points ({@code true}) or none ({@code false}), or {@code
   *     null} for both
   * @param tiersEnabled whether tiers are on; while off, no member has a tier
   * @param now the time an override is checked against
   * @param sort the order
   * @param descending whether the order is largest, latest or last first
   */
  public record MemberSearch(
      String pattern,
      UUID tierId,
      boolean withoutTier,
      Boolean hasBalance,
      boolean tiersEnabled,
      Instant now,
      MemberSort sort,
      boolean descending) {}

  /**
   * Where a page of members ended.
   *
   * @param value the last row's sort value: an {@link Integer}, an {@link Instant} or a {@link
   *     String}, as the sort reads it
   * @param memberId the last row's member
   */
  public record Keyset(Object value, UUID memberId) {}

  /**
   * Who a member is.
   *
   * @param memberId the member
   * @param userId the user who is the member
   * @param name their name
   * @param email their email
   * @param accountActive whether their account can sign in; false once it is disabled
   */
  public record MemberIdentity(
      UUID memberId, UUID userId, String name, String email, boolean accountActive) {}
}

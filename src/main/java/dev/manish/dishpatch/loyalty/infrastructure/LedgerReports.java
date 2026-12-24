package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LedgerLine;
import dev.manish.dishpatch.loyalty.domain.Redemption;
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
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Reads the points ledger for staff (KAN-127, KAN-128): every row with the member's name and email,
 * the campaign or reward it names and who made it, and the redemptions among them with whether each
 * was given back, newest first, read by keyset on the row's time and id or streamed for an export.
 * Plain SQL for the current tenant, because the names live in other tables, the member's in the
 * identity module's published view, {@code identity_user_directory} (ADR 0002).
 */
@Component
public class LedgerReports {

  /**
   * Rows an export reads from the database at a time. The exports run in a read-only transaction,
   * so with a positive fetch size the PostgreSQL driver reads through a cursor instead of loading
   * every row before the first is written.
   */
  static final int EXPORT_FETCH_SIZE = 500;

  // A redemption is given back when a row reverses it.
  static final String NOT_REVERSED =
      """
      NOT EXISTS (SELECT 1 FROM loyalty_ledger_entries x
                   WHERE x.tenant_id = e.tenant_id AND x.reverses_entry_id = e.id)\
      """;

  private static final String SEARCH =
      "(lower(u.name) LIKE :pattern ESCAPE '\\' OR u.email LIKE :pattern ESCAPE '\\')";

  private static final String AFTER = "(e.created_at, e.id) < (:afterAt, :afterId)";

  private final TenantJdbc jdbc;

  /**
   * Creates the reader.
   *
   * @param jdbc SQL for the current tenant
   */
  public LedgerReports(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * One page of ledger rows, newest first.
   *
   * @param search the filters
   * @param afterAt the time of the last row of the previous page, or {@code null} for the first
   * @param afterId the id of that row, or {@code null} for the first page
   * @param limit the most rows to return
   * @return the rows
   */
  public List<LedgerLine> entries(LedgerSearch search, Instant afterAt, UUID afterId, int limit) {
    return entriesQuery(search, afterAt, afterId, limit).query(LedgerReports::entry).list();
  }

  /**
   * Hands the ledger rows to a consumer one by one as the database returns them, newest first, for
   * an export.
   *
   * @param search the filters
   * @param limit the most rows
   * @param rows takes each row
   */
  public void eachEntry(LedgerSearch search, int limit, Consumer<LedgerLine> rows) {
    entriesQuery(search, null, null, limit)
        .withFetchSize(EXPORT_FETCH_SIZE)
        .query((RowCallbackHandler) row -> rows.accept(entry(row, 0)));
  }

  /**
   * One page of redemptions, newest first.
   *
   * @param search the filters
   * @param afterAt the time of the last row of the previous page, or {@code null} for the first
   * @param afterId the id of that row, or {@code null} for the first page
   * @param limit the most rows to return
   * @return the redemptions
   */
  public List<Redemption> redemptions(
      RedemptionSearch search, Instant afterAt, UUID afterId, int limit) {
    return redemptionsQuery(search, afterAt, afterId, limit)
        .query(LedgerReports::redemption)
        .list();
  }

  /**
   * Hands the redemptions to a consumer one by one, newest first, for an export.
   *
   * @param search the filters
   * @param limit the most rows
   * @param rows takes each redemption
   */
  public void eachRedemption(RedemptionSearch search, int limit, Consumer<Redemption> rows) {
    redemptionsQuery(search, null, null, limit)
        .withFetchSize(EXPORT_FETCH_SIZE)
        .query((RowCallbackHandler) row -> rows.accept(redemption(row, 0)));
  }

  /** The ledger query with the filters and the keyset bound. */
  JdbcClient.StatementSpec entriesQuery(
      LedgerSearch search, Instant afterAt, UUID afterId, int limit) {
    SqlFilters filters = new SqlFilters();
    filters.add(search.memberId(), "e.member_id = :memberId", "memberId");
    filters.add(
        search.types().isEmpty() ? null : names(search.types()),
        "e.entry_type IN (:types)",
        "types");
    filters.add(time(search.from()), "e.created_at >= :from", "from");
    filters.add(time(search.to()), "e.created_at < :to", "to");
    filters.add(search.campaignId(), "e.campaign_id = :campaignId", "campaignId");
    filters.add(search.rewardId(), "e.reward_id = :rewardId", "rewardId");
    filters.add(search.pattern(), SEARCH, "pattern");
    if (afterAt != null) {
      filters.add(AFTER, Map.of("afterAt", time(afterAt), "afterId", afterId));
    }
    return jdbc.sql(entriesSql(filters.where())).params(filters.values()).param("limit", limit);
  }

  /**
   * The ledger query's SQL, newest first, so a test can read its plan.
   *
   * @param where the filters' conditions, each after {@code AND}
   * @return the SQL, naming {@code :tenantId}, {@code :limit} and the filters' values
   */
  // The SQL is held in a local so the text block starts on its own line, as the style asks.
  @SuppressWarnings("InlineFormatString")
  static String entriesSql(String where) {
    String sql =
        """
            SELECT e.id, e.entry_type, e.points, e.balance_after, e.reason, e.internal_note,
                   e.order_id, e.campaign_id, c.name AS campaign_name, e.reward_id,
                   r.name AS reward_name,
                   e.created_by, cu.name AS created_by_name, e.created_at,
                   m.user_id, u.name AS member_name, u.email AS member_email
              FROM loyalty_ledger_entries e
              JOIN loyalty_members m ON m.tenant_id = e.tenant_id AND m.id = e.member_id
              JOIN identity_user_directory u ON u.tenant_id = m.tenant_id AND u.user_id = m.user_id
              LEFT JOIN loyalty_campaigns c ON c.tenant_id = e.tenant_id AND c.id = e.campaign_id
              LEFT JOIN loyalty_rewards r ON r.tenant_id = e.tenant_id AND r.id = e.reward_id
              LEFT JOIN identity_user_directory cu ON cu.tenant_id = e.tenant_id AND cu.user_id = e.created_by
             WHERE e.tenant_id = :tenantId%s
             ORDER BY e.created_at DESC, e.id DESC
             FETCH FIRST :limit ROWS ONLY
        """;
    return sql.formatted(where);
  }

  /**
   * The redemption query with the filters and the keyset bound. A redemption is given back when a
   * row reverses it, the same rule the reward caps count by.
   */
  JdbcClient.StatementSpec redemptionsQuery(
      RedemptionSearch search, Instant afterAt, UUID afterId, int limit) {
    SqlFilters filters = new SqlFilters();
    filters.add(search.memberId(), "e.member_id = :memberId", "memberId");
    filters.add(time(search.from()), "e.created_at >= :from", "from");
    filters.add(time(search.to()), "e.created_at < :to", "to");
    if (search.kind() != null) {
      filters.add(
          search.kind() == Redemption.Kind.REWARD
              ? "e.reward_id IS NOT NULL"
              : "e.reward_id IS NULL",
          Map.of());
    }
    filters.add(search.rewardId(), "e.reward_id = :rewardId", "rewardId");
    filters.add(search.pattern(), SEARCH, "pattern");
    if (!search.includeReversed()) {
      filters.add(NOT_REVERSED, Map.of());
    }
    if (afterAt != null) {
      filters.add(AFTER, Map.of("afterAt", time(afterAt), "afterId", afterId));
    }
    return jdbc.sql(redemptionsSql(filters.where())).params(filters.values()).param("limit", limit);
  }

  /**
   * The redemption query's SQL, newest first, so a test can read its plan.
   *
   * @param where the filters' conditions, each after {@code AND}
   * @return the SQL, naming {@code :tenantId}, {@code :limit} and the filters' values
   */
  // The SQL is held in a local so the text block starts on its own line, as the style asks.
  @SuppressWarnings("InlineFormatString")
  static String redemptionsSql(String where) {
    String sql =
        """
            SELECT e.id, e.created_at, e.points, e.order_id, e.reward_id, r.name AS reward_name,
                   m.user_id, u.name AS member_name, u.email AS member_email,
                   (SELECT MIN(x.created_at) FROM loyalty_ledger_entries x
                     WHERE x.tenant_id = e.tenant_id AND x.reverses_entry_id = e.id)
                       AS reversed_at
              FROM loyalty_ledger_entries e
              JOIN loyalty_members m ON m.tenant_id = e.tenant_id AND m.id = e.member_id
              JOIN identity_user_directory u ON u.tenant_id = m.tenant_id AND u.user_id = m.user_id
              LEFT JOIN loyalty_rewards r ON r.tenant_id = e.tenant_id AND r.id = e.reward_id
             WHERE e.tenant_id = :tenantId AND e.entry_type = 'REDEEM'%s
             ORDER BY e.created_at DESC, e.id DESC
             FETCH FIRST :limit ROWS ONLY
        """;
    return sql.formatted(where);
  }

  /** Maps one row of the redemption query. */
  static Redemption redemption(ResultSet row, int number) throws SQLException {
    UUID rewardId = row.getObject("reward_id", UUID.class);
    return new Redemption(
        row.getObject("id", UUID.class),
        instant(row.getObject("created_at", OffsetDateTime.class)),
        new LedgerLine.LedgerMember(
            row.getObject("user_id", UUID.class),
            row.getString("member_name"),
            row.getString("member_email")),
        rewardId == null ? Redemption.Kind.POINTS : Redemption.Kind.REWARD,
        rewardId,
        row.getString("reward_name"),
        -row.getInt("points"),
        row.getObject("order_id", UUID.class),
        instant(row.getObject("reversed_at", OffsetDateTime.class)));
  }

  /** Maps one row of the ledger query. */
  static LedgerLine entry(ResultSet row, int number) throws SQLException {
    return new LedgerLine(
        row.getObject("id", UUID.class),
        LedgerEntry.Type.valueOf(row.getString("entry_type")),
        row.getInt("points"),
        row.getInt("balance_after"),
        row.getString("reason"),
        row.getString("internal_note"),
        row.getObject("order_id", UUID.class),
        row.getObject("campaign_id", UUID.class),
        row.getString("campaign_name"),
        row.getObject("reward_id", UUID.class),
        row.getString("reward_name"),
        row.getObject("created_by", UUID.class),
        row.getString("created_by_name"),
        instant(row.getObject("created_at", OffsetDateTime.class)),
        new LedgerLine.LedgerMember(
            row.getObject("user_id", UUID.class),
            row.getString("member_name"),
            row.getString("member_email")));
  }

  static OffsetDateTime time(Instant instant) {
    return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  static Instant instant(OffsetDateTime time) {
    return time == null ? null : time.toInstant();
  }

  private static List<String> names(Collection<LedgerEntry.Type> types) {
    return types.stream().map(Enum::name).sorted().toList();
  }

  /**
   * What redemptions to find.
   *
   * @param memberId only this member's redemptions, or {@code null} for every member
   * @param from only those at or after this time, or {@code null}
   * @param to only those before this time, or {@code null}
   * @param kind only rewards or only pay with points, or {@code null} for both
   * @param rewardId only redemptions of this reward, or {@code null}
   * @param pattern a {@code LIKE} pattern for the member's lower-case name or email, with {@code \}
   *     escaping, or {@code null} for every member
   * @param includeReversed whether to include redemptions given back
   */
  public record RedemptionSearch(
      UUID memberId,
      Instant from,
      Instant to,
      Redemption.Kind kind,
      UUID rewardId,
      String pattern,
      boolean includeReversed) {

    /**
     * The same search for one member.
     *
     * @param member the member's id
     * @return the changed search
     */
    public RedemptionSearch withMember(UUID member) {
      return new RedemptionSearch(member, from, to, kind, rewardId, pattern, includeReversed);
    }
  }

  /**
   * What ledger rows to find.
   *
   * @param memberId only this member's rows, or {@code null} for every member
   * @param types only rows of these types; empty for every type
   * @param from only rows written at or after this time, or {@code null}
   * @param to only rows written before this time, or {@code null}
   * @param campaignId only rows naming this campaign, or {@code null}
   * @param rewardId only rows naming this reward, or {@code null}
   * @param pattern a {@code LIKE} pattern for the member's lower-case name or email, with {@code \}
   *     escaping, or {@code null} for every member
   */
  public record LedgerSearch(
      UUID memberId,
      Set<LedgerEntry.Type> types,
      Instant from,
      Instant to,
      UUID campaignId,
      UUID rewardId,
      String pattern) {

    /** Copies the types. */
    public LedgerSearch {
      types = Set.copyOf(types);
    }

    /**
     * The same search for one member.
     *
     * @param member the member's id
     * @return the changed search
     */
    public LedgerSearch withMember(UUID member) {
      return new LedgerSearch(member, types, from, to, campaignId, rewardId, pattern);
    }
  }
}

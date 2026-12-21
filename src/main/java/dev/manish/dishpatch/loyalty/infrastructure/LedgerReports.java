package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LedgerLine;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Reads the points ledger for staff (KAN-127, KAN-128): every row with the member's name and email,
 * the campaign or reward it names and who made it, newest first, read by keyset on the row's time
 * and id. Plain SQL for the current tenant, because the names live in other tables, the member's in
 * the identity module's published view, {@code identity_user_directory} (ADR 0002).
 */
@Component
public class LedgerReports {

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

  /** The ledger query with the filters and the keyset bound. */
  JdbcClient.StatementSpec entriesQuery(
      LedgerSearch search, Instant afterAt, UUID afterId, int limit) {
    Filters filters = new Filters();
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
    return jdbc.sql(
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
            """
                .formatted(filters.where()))
        .params(filters.values())
        .param("limit", limit);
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
  }
}

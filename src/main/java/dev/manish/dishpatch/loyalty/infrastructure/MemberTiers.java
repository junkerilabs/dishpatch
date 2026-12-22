package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.stereotype.Component;

/**
 * Reads members with their qualifying points in batches and moves their tier, for the tier refresh.
 * Plain SQL, so a batch is one query instead of one per member.
 *
 * <p>Qualifying points are the sum of the ledger rows that count toward a tier (earns, campaign and
 * birthday bonuses, reversed earns and points owed paid back, ADR 0018) since the start of the tier
 * window.
 */
@Component
public class MemberTiers {

  // The rows stay locked until the batch commits, so two refreshes running at once take turns on
  // each member: the second sees the tier the first wrote and records no second change. %s is the
  // rest of the WHERE clause: a batch after a member, or one member.
  private static final String MEMBERS =
      """
      SELECT m.id, m.tier_id, m.tier_override_id, m.tier_override_until,
             COALESCE((SELECT SUM(e.points)
                         FROM loyalty_ledger_entries e
                        WHERE e.tenant_id = m.tenant_id AND e.member_id = m.id
                          AND e.entry_type IN ('EARN', 'CAMPAIGN_BONUS', 'BIRTHDAY_BONUS',
                                               'EARN_REVERSAL', 'OWED_RECOVERY')
                          AND e.created_at >= :since), 0) AS qualifying_points
        FROM loyalty_members m
       WHERE m.tenant_id = :tenantId AND %s
         FOR UPDATE OF m
      """;

  private static final String PAGE =
      MEMBERS.formatted("m.id > :after ORDER BY m.id FETCH FIRST :limit ROWS ONLY");

  private static final String ONE = MEMBERS.formatted("m.id = :memberId");

  // The version moves too, so a staff change to the member saved from an older read fails rather
  // than writing the old tier back.
  private static final String MOVE =
      """
      UPDATE loyalty_members
         SET tier_id = :tierId, version = version + 1
       WHERE tenant_id = :tenantId AND id = :memberId
      """;

  private static final String RECORD_CHANGE =
      """
      INSERT INTO loyalty_tier_changes
             (id, tenant_id, member_id, from_tier_id, to_tier_id, reason, note, created_by)
      SELECT :id, m.tenant_id, m.id, :fromTierId, :toTierId, :reason, :note, :createdBy
        FROM loyalty_members m
       WHERE m.tenant_id = :tenantId AND m.id = :memberId
      """;

  private static final String COUNT_BY_TIER =
      """
      SELECT tier_id, COUNT(*) AS members
        FROM loyalty_members
       WHERE tenant_id = :tenantId AND tier_id IN (:tierIds)
       GROUP BY tier_id
      """;

  // The start of time for a window that counts every month.
  private static final OffsetDateTime EVER =
      OffsetDateTime.of(1970, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);

  private static final UUID FIRST = new UUID(0, 0);

  private final TenantJdbc jdbc;

  /**
   * Creates the helper.
   *
   * @param jdbc SQL for the current tenant
   */
  public MemberTiers(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The next members by id, with the tier they have and their qualifying points, locked until the
   * transaction ends.
   *
   * @param after the last member of the previous batch, or {@code null} to start
   * @param since the start of the tier window, or {@code null} for every month
   * @param limit the most to return
   * @return the members, by id
   */
  public List<MemberTier> page(UUID after, Instant since, int limit) {
    return jdbc.sql(PAGE)
        .param("after", after == null ? FIRST : after)
        .param("since", since(since))
        .param("limit", limit)
        .query(MemberTiers::memberTier)
        .list();
  }

  /**
   * One member, with the tier they have and their qualifying points, locked until the transaction
   * ends, for a refresh after their points moved.
   *
   * @param memberId the member
   * @param since the start of the tier window, or {@code null} for every month
   * @return the member, or empty when the current tenant has no such member
   */
  public Optional<MemberTier> one(UUID memberId, Instant since) {
    return jdbc.sql(ONE)
        .param("memberId", memberId)
        .param("since", since(since))
        .query(MemberTiers::memberTier)
        .optional();
  }

  private static OffsetDateTime since(Instant since) {
    return since == null ? EVER : OffsetDateTime.ofInstant(since, ZoneOffset.UTC);
  }

  private static MemberTier memberTier(ResultSet row, int number) throws SQLException {
    return new MemberTier(
        row.getObject("id", UUID.class),
        row.getObject("tier_id", UUID.class),
        row.getObject("tier_override_id", UUID.class),
        instant(row.getObject("tier_override_until", OffsetDateTime.class)),
        row.getLong("qualifying_points"));
  }

  /**
   * Sets the tier a member's points reach.
   *
   * @param memberId the member
   * @param tierId the tier, or {@code null} for none
   */
  public void move(UUID memberId, UUID tierId) {
    jdbc.sql(MOVE).param("memberId", memberId).param("tierId", tierId, Types.OTHER).update();
  }

  /**
   * Records a change of the tier in force for a member.
   *
   * @param memberId the member
   * @param fromTierId the tier before, or {@code null} for none
   * @param toTierId the tier after, or {@code null} for none
   * @param reason one of the reasons V400 allows, such as {@code QUALIFIED}
   */
  public void recordChange(UUID memberId, UUID fromTierId, UUID toTierId, String reason) {
    recordChange(memberId, fromTierId, toTierId, reason, null, null);
  }

  /**
   * Records a change of the tier in force for a member that a member of staff made, such as setting
   * or clearing an override (KAN-127).
   *
   * @param memberId the member
   * @param fromTierId the tier before, or {@code null} for none
   * @param toTierId the tier after, or {@code null} for none
   * @param reason one of the reasons V400 allows, such as {@code OVERRIDE_SET}
   * @param note why, up to 255 characters, or {@code null}
   * @param createdBy the member of staff, or {@code null} for the system
   */
  public void recordChange(
      UUID memberId, UUID fromTierId, UUID toTierId, String reason, String note, UUID createdBy) {
    jdbc.sql(RECORD_CHANGE)
        .param("id", UUID.randomUUID())
        .param("memberId", memberId)
        .param("fromTierId", fromTierId, Types.OTHER)
        .param("toTierId", toTierId, Types.OTHER)
        .param("reason", reason)
        .param("note", note, Types.VARCHAR)
        .param("createdBy", createdBy, Types.OTHER)
        .update();
  }

  /**
   * Sets the tier each of a batch of members' points reach, as one JDBC batch of single-row
   * updates.
   *
   * @param moves the members and their tiers
   */
  public void moveAll(List<Move> moves) {
    jdbc.batchUpdate(
        MOVE,
        moves.stream()
            .map(move -> Map.of("memberId", move.memberId(), "tierId", uuid(move.tierId())))
            .toList());
  }

  /**
   * Records a batch of changes of the tier in force, as one JDBC batch of single-row inserts.
   *
   * @param changes the changes
   */
  public void recordChanges(List<Change> changes) {
    jdbc.batchUpdate(
        RECORD_CHANGE,
        changes.stream()
            .map(change ->
                Map.of(
                    "id", UUID.randomUUID(),
                    "memberId", change.memberId(),
                    "fromTierId", uuid(change.from()),
                    "toTierId", uuid(change.to()),
                    "reason", change.reason(),
                    "note", new SqlParameterValue(Types.VARCHAR, null),
                    "createdBy", uuid(null)))
            .toList());
  }

  /**
   * How many members each tier's points reach.
   *
   * @param tierIds the tiers, a page of them
   * @return the count for each tier that has members; tiers with none are left out
   */
  public Map<UUID, Long> countByTier(Collection<UUID> tierIds) {
    if (tierIds.isEmpty()) {
      return Map.of();
    }
    return jdbc
        .sql(COUNT_BY_TIER)
        .param("tierIds", tierIds)
        .query((row, number) ->
            Map.entry(row.getObject("tier_id", UUID.class), row.getLong("members")))
        .list()
        .stream()
        .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  /** A tier id that may be {@code null}, typed so the driver binds a {@code null} as one. */
  private static SqlParameterValue uuid(UUID id) {
    return new SqlParameterValue(Types.OTHER, id);
  }

  private static Instant instant(OffsetDateTime time) {
    return time == null ? null : time.toInstant();
  }

  /**
   * A member as the tier refresh sees them.
   *
   * @param memberId the member
   * @param tierId the tier their points reached at the last refresh, or {@code null}
   * @param overrideId the tier staff set, or {@code null}
   * @param overrideUntil when the tier staff set ends, or {@code null}
   * @param qualifyingPoints their qualifying points now, possibly below zero
   */
  public record MemberTier(
      UUID memberId, UUID tierId, UUID overrideId, Instant overrideUntil, long qualifyingPoints) {}

  /**
   * A member's new tier from their points.
   *
   * @param memberId the member
   * @param tierId the tier, or {@code null} for none
   */
  public record Move(UUID memberId, UUID tierId) {}

  /**
   * A change of a member's tier in force.
   *
   * @param memberId the member
   * @param from the tier before, or {@code null} for none
   * @param to the tier after, or {@code null} for none
   * @param reason one of the reasons V400 allows, such as {@code QUALIFIED}
   */
  public record Change(UUID memberId, UUID from, UUID to, String reason) {}
}

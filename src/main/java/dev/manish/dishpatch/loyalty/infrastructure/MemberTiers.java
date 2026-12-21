package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Reads members with their qualifying points in batches and moves their tier, for the tier refresh.
 * Plain SQL, so a batch is one query instead of one per member.
 *
 * <p>Qualifying points are the sum of the ledger rows that count toward a tier (earns, campaign and
 * birthday bonuses and reversed earns, ADR 0018) since the start of the tier window.
 */
@Component
public class MemberTiers {

  // The rows stay locked until the batch commits, so two refreshes running at once take turns on
  // each member: the second sees the tier the first wrote and records no second change.
  private static final String PAGE =
      """
      SELECT m.id, m.tier_id, m.tier_override_id, m.tier_override_until,
             COALESCE((SELECT SUM(e.points)
                         FROM loyalty_ledger_entries e
                        WHERE e.tenant_id = m.tenant_id AND e.member_id = m.id
                          AND e.entry_type IN
                              ('EARN', 'CAMPAIGN_BONUS', 'BIRTHDAY_BONUS', 'EARN_REVERSAL')
                          AND e.created_at >= :since), 0) AS qualifying_points
        FROM loyalty_members m
       WHERE m.tenant_id = :tenantId AND m.id > :after
       ORDER BY m.id
       LIMIT :limit
         FOR UPDATE OF m
      """;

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
      INSERT INTO loyalty_tier_changes (id, tenant_id, member_id, from_tier_id, to_tier_id, reason)
      SELECT :id, m.tenant_id, m.id, :fromTierId, :toTierId, :reason
        FROM loyalty_members m
       WHERE m.tenant_id = :tenantId AND m.id = :memberId
      """;

  // Moves a batch of members in one statement; the ids and tiers are passed as two arrays of the
  // same length, the tier null for none.
  private static final String MOVE_ALL =
      """
      UPDATE loyalty_members m
         SET tier_id = v.tier_id, version = m.version + 1
        FROM unnest(CAST(:memberIds AS uuid[]), CAST(:tierIds AS uuid[])) AS v(member_id, tier_id)
       WHERE m.tenant_id = :tenantId AND m.id = v.member_id
      """;

  // Records a batch of changes in one statement, one array per column.
  private static final String RECORD_CHANGES =
      """
      INSERT INTO loyalty_tier_changes (id, tenant_id, member_id, from_tier_id, to_tier_id, reason)
      SELECT v.id, m.tenant_id, m.id, v.from_tier_id, v.to_tier_id, v.reason
        FROM unnest(CAST(:ids AS uuid[]), CAST(:memberIds AS uuid[]),
                    CAST(:fromTierIds AS uuid[]), CAST(:toTierIds AS uuid[]),
                    CAST(:reasons AS text[]))
             AS v(id, member_id, from_tier_id, to_tier_id, reason)
        JOIN loyalty_members m ON m.tenant_id = :tenantId AND m.id = v.member_id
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
        .param("since", since == null ? EVER : OffsetDateTime.ofInstant(since, ZoneOffset.UTC))
        .param("limit", limit)
        .query((row, number) ->
            new MemberTier(
                row.getObject("id", UUID.class),
                row.getObject("tier_id", UUID.class),
                row.getObject("tier_override_id", UUID.class),
                instant(row.getObject("tier_override_until", OffsetDateTime.class)),
                row.getLong("qualifying_points")))
        .list();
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
    jdbc.sql(RECORD_CHANGE)
        .param("id", UUID.randomUUID())
        .param("memberId", memberId)
        .param("fromTierId", fromTierId, Types.OTHER)
        .param("toTierId", toTierId, Types.OTHER)
        .param("reason", reason)
        .update();
  }

  /**
   * Sets the tier each of a batch of members' points reach, in one statement.
   *
   * @param moves the members and their tiers
   */
  public void moveAll(List<Move> moves) {
    if (moves.isEmpty()) {
      return;
    }
    jdbc.sql(MOVE_ALL)
        .param("memberIds", moves.stream().map(Move::memberId).toArray(UUID[]::new), Types.ARRAY)
        .param("tierIds", moves.stream().map(Move::tierId).toArray(UUID[]::new), Types.ARRAY)
        .update();
  }

  /**
   * Records a batch of changes of the tier in force, in one statement.
   *
   * @param changes the changes
   */
  public void recordChanges(List<Change> changes) {
    if (changes.isEmpty()) {
      return;
    }
    jdbc.sql(RECORD_CHANGES)
        .param(
            "ids", changes.stream().map(c -> UUID.randomUUID()).toArray(UUID[]::new), Types.ARRAY)
        .param(
            "memberIds", changes.stream().map(Change::memberId).toArray(UUID[]::new), Types.ARRAY)
        .param("fromTierIds", changes.stream().map(Change::from).toArray(UUID[]::new), Types.ARRAY)
        .param("toTierIds", changes.stream().map(Change::to).toArray(UUID[]::new), Types.ARRAY)
        .param("reasons", changes.stream().map(Change::reason).toArray(String[]::new), Types.ARRAY)
        .update();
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

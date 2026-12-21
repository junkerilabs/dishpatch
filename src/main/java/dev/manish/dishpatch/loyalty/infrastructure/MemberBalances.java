package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Creates members and moves their cached balances with single statements, and compares those
 * balances with the ledger. Run the changes inside the ledger's transaction, so the balance and its
 * ledger row are written or rolled back together.
 */
@Component
public class MemberBalances {

  // The user is read from the identity module's published view, so a user of another tenant, or
  // none, creates no member.
  private static final String CREATE =
      """
      INSERT INTO loyalty_members (id, tenant_id, user_id)
      SELECT :id, u.tenant_id, u.user_id
        FROM identity_user_directory u
       WHERE u.tenant_id = :tenantId AND u.user_id = :userId
      ON CONFLICT (tenant_id, user_id) DO NOTHING
      """;

  private static final String FIND_BY_USER =
      """
      SELECT id FROM loyalty_members WHERE tenant_id = :tenantId AND user_id = :userId
      """;

  private static final String LOCK =
      """
      SELECT id FROM loyalty_members WHERE tenant_id = :tenantId AND id = :memberId FOR UPDATE
      """;

  // The condition on the balance is what keeps it from going below zero, whatever runs at once.
  private static final String ADD =
      """
      UPDATE loyalty_members
         SET balance = balance + :points,
             lifetime_points = GREATEST(lifetime_points + :lifetimePoints, 0),
             last_activity_at = CASE WHEN :activity THEN :now ELSE last_activity_at END
       WHERE tenant_id = :tenantId AND id = :memberId AND balance + :points >= 0
      RETURNING balance
      """;

  private static final String POINTS =
      """
      SELECT balance, points_owed, bonus_points_owed FROM loyalty_members WHERE tenant_id = :tenantId AND id = :memberId
      """;

  // Owed points rise when a take-back finds too small a balance, and fall when earnings pay them
  // back; the condition keeps them from going below zero and the bonus share within the total.
  private static final String ADD_OWED =
      """
      UPDATE loyalty_members
         SET points_owed = points_owed + :points,
             bonus_points_owed = bonus_points_owed + :bonusPoints
       WHERE tenant_id = :tenantId AND id = :memberId
         AND points_owed + :points >= 0
         AND bonus_points_owed + :bonusPoints >= 0
         AND bonus_points_owed + :bonusPoints <= points_owed + :points
      """;

  private static final String MISMATCHES =
      """
      SELECT m.id AS member_id, m.balance, COALESCE(SUM(e.points), 0) AS ledger_points
        FROM loyalty_members m
        LEFT JOIN loyalty_ledger_entries e
          ON e.tenant_id = m.tenant_id AND e.member_id = m.id
       WHERE m.tenant_id = :tenantId
       GROUP BY m.id, m.balance
      HAVING m.balance <> COALESCE(SUM(e.points), 0)
       ORDER BY m.id
       LIMIT :limit
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the helper.
   *
   * @param jdbc SQL for the current tenant
   */
  public MemberBalances(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Makes a user a member unless they are one already. Concurrent calls for one user make one
   * member: the second waits for the first and then finds its row.
   *
   * @param userId the user
   * @return the member's id, or empty when the current tenant has no such user
   */
  public Optional<UUID> memberFor(UUID userId) {
    jdbc.sql(CREATE).param("id", UUID.randomUUID()).param("userId", userId).update();
    return jdbc.sql(FIND_BY_USER).param("userId", userId).query(UUID.class).optional();
  }

  /**
   * Locks a member's row until the transaction ends, so postings for one member run one at a time
   * and a repeated posting finds the row the first one wrote.
   *
   * @param memberId the member
   * @return true when locked, false when the current tenant has no such member
   */
  public boolean lock(UUID memberId) {
    return jdbc.sql(LOCK).param("memberId", memberId).query(UUID.class).optional().isPresent();
  }

  /**
   * Adds points to a member's balance, unless that would take it below zero.
   *
   * @param memberId the member
   * @param points the signed points
   * @param lifetimePoints what to add to the lifetime points, which stop at zero
   * @param activity whether this restarts the expiry clock
   * @param now the time of the change
   * @return the new balance, or empty when the balance is too small or there is no such member
   */
  public OptionalInt add(
      UUID memberId, int points, int lifetimePoints, boolean activity, Instant now) {
    return jdbc.sql(ADD)
        .param("memberId", memberId)
        .param("points", points)
        .param("lifetimePoints", lifetimePoints)
        .param("activity", activity)
        .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
        .query(Integer.class)
        .optional()
        .map(OptionalInt::of)
        .orElseGet(OptionalInt::empty);
  }

  /**
   * A member's balance and points owed as they are now, read past any member loaded earlier in the
   * transaction. Lock the member first so they cannot change before the transaction ends.
   *
   * @param memberId the member
   * @return the points, or empty when the current tenant has no such member
   */
  public Optional<Points> points(UUID memberId) {
    return jdbc.sql(POINTS)
        .param("memberId", memberId)
        .query((row, number) ->
            new Points(
                row.getInt("balance"), row.getInt("points_owed"), row.getInt("bonus_points_owed")))
        .optional();
  }

  /**
   * Raises (positive) or lowers (negative) the points a member owes, never below zero. Run it in
   * the transaction that writes the ledger rows that explain the change.
   *
   * @param memberId the member
   * @param points the signed change
   * @param bonusPoints the signed change to the part that came from a signup bonus, within points
   * @throws IllegalStateException if the member owes fewer points than are paid back, or there is
   *     no such member
   */
  public void addOwed(UUID memberId, int points, int bonusPoints) {
    int changed =
        jdbc.sql(ADD_OWED)
            .param("memberId", memberId)
            .param("points", points)
            .param("bonusPoints", bonusPoints)
            .update();
    if (changed != 1) {
      throw new IllegalStateException(
          "Cannot change member %s's points owed by %d".formatted(memberId, points));
    }
  }

  /**
   * The members whose cached balance differs from the sum of their ledger rows. There should never
   * be any; the nightly check reports them.
   *
   * @param limit the most to return
   * @return the members, by id
   */
  public List<Mismatch> mismatches(int limit) {
    return jdbc.sql(MISMATCHES)
        .param("limit", limit)
        .query((row, number) ->
            new Mismatch(
                row.getObject("member_id", UUID.class),
                row.getInt("balance"),
                row.getLong("ledger_points")))
        .list();
  }

  /**
   * A member whose cached balance does not match the ledger.
   *
   * @param memberId the member
   * @param balance the cached balance
   * @param ledgerPoints the sum of the member's ledger rows
   */
  public record Mismatch(UUID memberId, int balance, long ledgerPoints) {}

  /**
   * A member's points now.
   *
   * @param balance the points they can spend
   * @param owed the points they owe from take-backs their balance could not cover
   * @param bonusOwed the part of {@code owed} that came from a signup bonus
   */
  public record Points(int balance, int owed, int bonusOwed) {}
}

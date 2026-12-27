package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** A customer's membership and points for their account's export and deletion (KAN-69). */
@Component
public class CustomerMemberRows {

  private static final String MEMBERSHIP =
      """
      SELECT balance AS "balance", lifetime_points AS "lifetimePoints",
             created_at AS "joinedAt", left_at AS "leftAt",
             birth_month AS "birthMonth", birth_day AS "birthDay"
      FROM loyalty_members
      WHERE tenant_id = :tenantId AND user_id = :userId
      """;

  // Staff notes and who made a change stay out, as in the customer's own history (KAN-125).
  private static final String POINTS =
      """
      SELECT e.entry_type AS "type", e.points AS "points", e.balance_after AS "balanceAfter",
             e.reason AS "reason", e.order_id AS "orderId", e.created_at AS "createdAt"
      FROM loyalty_ledger_entries e
      JOIN loyalty_members m ON m.tenant_id = e.tenant_id AND m.id = e.member_id
      WHERE e.tenant_id = :tenantId AND m.user_id = :userId
      ORDER BY e.created_at DESC, e.id DESC
      LIMIT 10000
      """;

  private static final String ERASE =
      """
      UPDATE loyalty_members
      SET birth_month = NULL, birth_day = NULL, birthday_set_at = NULL,
          left_at = COALESCE(left_at, CURRENT_TIMESTAMP),
          version = version + 1
      WHERE tenant_id = :tenantId AND user_id = :userId
      """;

  private final TenantJdbc jdbc;

  CustomerMemberRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The customer's membership.
   *
   * @param userId the customer
   * @return one row, or none when they never joined
   */
  public List<Map<String, Object>> membership(UUID userId) {
    return jdbc.sql(MEMBERSHIP).param("userId", userId).query().listOfRows();
  }

  /**
   * The customer's points history, newest first.
   *
   * @param userId the customer
   * @return the rows, at most ten thousand
   */
  public List<Map<String, Object>> points(UUID userId) {
    return jdbc.sql(POINTS).param("userId", userId).query().listOfRows();
  }

  /**
   * Forgets the birthday and takes the customer out of the program.
   *
   * @param userId the customer
   */
  public void erase(UUID userId) {
    jdbc.sql(ERASE).param("userId", userId).update();
  }
}

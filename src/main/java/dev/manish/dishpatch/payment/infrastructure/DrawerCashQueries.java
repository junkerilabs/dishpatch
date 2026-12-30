package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/** Adds up the cash that a drawer session's payments and refunds moved (KAN-377). */
@Repository
public class DrawerCashQueries {

  private static final String PAYMENTS =
      """
      SELECT coalesce(sum(amount), 0) AS amount, count(*) AS times
        FROM payments
       WHERE tenant_id = :tenantId AND drawer_session_id = :sessionId
      """;

  private static final String REFUNDS =
      """
      SELECT coalesce(sum(amount), 0) AS amount, count(*) AS times
        FROM refunds
       WHERE tenant_id = :tenantId AND drawer_session_id = :sessionId
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the queries.
   *
   * @param jdbc runs SQL in the current tenant
   */
  DrawerCashQueries(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The cash a session took for orders.
   *
   * @param sessionId the session
   * @return the total
   */
  public Total sales(UUID sessionId) {
    return total(PAYMENTS, sessionId);
  }

  /**
   * The cash a session gave back.
   *
   * @param sessionId the session
   * @return the total
   */
  public Total refunds(UUID sessionId) {
    return total(REFUNDS, sessionId);
  }

  private Total total(String sql, UUID sessionId) {
    return jdbc.sql(sql)
        .param("sessionId", sessionId)
        .query((row, index) -> new Total(row.getBigDecimal("amount"), row.getInt("times")))
        .single();
  }

  /**
   * An amount and how many times it was moved.
   *
   * @param amount the sum
   * @param times how many
   */
  public record Total(BigDecimal amount, int times) {}
}

package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.PaymentProvider;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/**
 * Adds up the cash that a drawer session's payments and refunds moved (KAN-377), and what its till
 * took and gave back in other ways meanwhile.
 */
@Repository
public class DrawerCashQueries {

  private static final String PAYMENTS =
      """
      SELECT coalesce(sum(amount), 0) AS amount, count(*) AS times
        FROM payments
       WHERE tenant_id = :tenantId AND drawer_session_id = :sessionId AND status = 'SUCCEEDED'
      """;

  private static final String REFUNDS =
      """
      SELECT coalesce(sum(amount), 0) AS amount, count(*) AS times
        FROM refunds
       WHERE tenant_id = :tenantId AND drawer_session_id = :sessionId
      """;

  // A payment that was put right counts when the guest paid, not when somebody put it right.
  private static final String OTHER_WAYS =
      """
      SELECT provider,
             sum(taken) AS taken, count(*) FILTER (WHERE payment) AS payments,
             sum(tip) AS tips,
             sum(returned) AS returned, count(*) FILTER (WHERE NOT payment) AS returns
        FROM (SELECT p.provider, TRUE AS payment, p.amount AS taken, p.tip, 0 AS returned
                FROM payments p
                LEFT JOIN payments wrong
                  ON wrong.tenant_id = p.tenant_id AND wrong.id = p.corrects_id
               WHERE p.tenant_id = :tenantId
                 AND coalesce(wrong.device_id, p.device_id) = :deviceId
                 AND coalesce(wrong.created_at, p.created_at) >= :from
                 AND coalesce(wrong.created_at, p.created_at) < :until
                 AND p.status = 'SUCCEEDED'
              UNION ALL
              SELECT p.provider, FALSE, 0, 0, r.amount
                FROM refunds r
                JOIN payments p
                  ON p.tenant_id = r.tenant_id AND p.id = r.payment_id
               WHERE r.tenant_id = :tenantId
                 AND r.device_id = :deviceId
                 AND r.created_at >= :from
                 AND r.created_at < :until
                 AND r.status = 'SUCCEEDED') moved
       WHERE provider NOT IN ('CASH', 'STRIPE')
       GROUP BY provider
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

  /**
   * What a till took and gave back in other ways than cash.
   *
   * @param deviceId the till
   * @param from when its drawer was opened
   * @param until when it was closed, or now
   * @return one total for each way that was used, in no order
   */
  @BoundedResult("one for each way that can be paid")
  public List<OtherWay> otherWays(UUID deviceId, Instant from, Instant until) {
    return jdbc.sql(OTHER_WAYS)
        .param("deviceId", deviceId)
        .param("from", Timestamp.from(from))
        .param("until", Timestamp.from(until))
        .query((row, index) ->
            new OtherWay(
                PaymentProvider.valueOf(row.getString("provider")),
                new Total(row.getBigDecimal("taken"), row.getInt("payments")),
                row.getBigDecimal("tips"),
                new Total(row.getBigDecimal("returned"), row.getInt("returns"))))
        .list();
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

  /**
   * What one way to pay came to.
   *
   * @param provider who holds the money
   * @param sales what was taken, tips included
   * @param tips the tips in it
   * @param refunds what was given back
   */
  public record OtherWay(PaymentProvider provider, Total sales, BigDecimal tips, Total refunds) {}
}

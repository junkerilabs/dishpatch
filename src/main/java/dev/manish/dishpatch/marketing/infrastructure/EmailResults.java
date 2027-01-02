package dev.manish.dishpatch.marketing.infrastructure;

import dev.manish.dishpatch.marketing.domain.EmailKind;
import dev.manish.dishpatch.marketing.domain.EmailResult;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.Currency;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** What each automatic email brought in (KAN-515), from the orders that used its codes. */
@Component
public class EmailResults {

  private static final String RESULTS =
      """
      SELECT s.kind, o.currency, COUNT(*) AS emails, COUNT(o.order_id) AS orders,
             SUM(o.kept) AS sales
        FROM automatic_email_sends s
        LEFT JOIN order_guest_orders o
          ON o.tenant_id = s.tenant_id
         AND o.coupon_id = s.coupon_id
       WHERE s.tenant_id = :tenantId
         AND s.status = 'SENT'
       GROUP BY s.kind, o.currency
       ORDER BY s.kind, o.currency
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the reader.
   *
   * @param jdbc runs the SQL in the current tenant
   */
  EmailResults(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The results of every email that sent something.
   *
   * @return the results by kind
   */
  public Map<EmailKind, EmailResult> all() {
    Map<EmailKind, EmailResult> results = new EnumMap<>(EmailKind.class);
    jdbc.sql(RESULTS)
        .query((row, n) -> {
          String currency = row.getString("currency");
          return Map.entry(
              EmailKind.valueOf(row.getString("kind")),
              new EmailResult(
                  row.getLong("emails"),
                  row.getLong("orders"),
                  currency == null
                      ? List.of()
                      : List.of(
                          new Money(row.getBigDecimal("sales"), Currency.getInstance(currency)))));
        })
        .list()
        .forEach(part -> results.merge(part.getKey(), part.getValue(), EmailResult::plus));
    return results;
  }
}

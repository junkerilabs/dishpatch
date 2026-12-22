package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Refund totals for one order, aggregated in SQL (KAN-259). Loading refunds and adding them up in
 * memory truncated at a batch size, so remaining-amount and unit checks undercounted past it; these
 * sums are exact however many refunds an order has. Raw SQL goes through {@link TenantJdbc}, so
 * every statement is bound to the current tenant.
 */
@Component
public class RefundAccounting {

  private final TenantJdbc jdbc;

  /**
   * Creates the accounting queries.
   *
   * @param jdbc runs tenant-bound SQL
   */
  RefundAccounting(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * What an order's pending refunds add up to: money still waiting on the provider, and the units
   * item refunds cover per order line.
   *
   * @param orderId the order
   * @param currency the order's currency
   * @return the pending totals, zero and empty when nothing is pending
   */
  public PendingTotals pendingForOrder(UUID orderId, Currency currency) {
    BigDecimal amount =
        jdbc.sql(
                """
                select coalesce(sum(amount), 0) from refunds
                where tenant_id = :tenantId and order_id = :orderId and status = 'PENDING'
                """)
            .param("orderId", orderId)
            .query(BigDecimal.class)
            .single();
    Map<UUID, Integer> units =
        jdbc
            .sql(
                """
                select ri.order_item_id, sum(ri.units) as units
                from refund_items ri
                join refunds r on r.id = ri.refund_id and r.tenant_id = ri.tenant_id
                where ri.tenant_id = :tenantId and r.order_id = :orderId
                  and r.status = 'PENDING'
                group by ri.order_item_id
                """)
            .param("orderId", orderId)
            .query((rs, row) ->
                Map.entry(rs.getObject("order_item_id", UUID.class), rs.getInt("units")))
            .list()
            .stream()
            .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    return new PendingTotals(new Money(amount, currency), units);
  }

  /**
   * Pending refund totals for one order.
   *
   * @param amount money waiting on the provider
   * @param units units per order line waiting on the provider
   */
  public record PendingTotals(Money amount, Map<UUID, Integer> units) {

    /** Copies the units. */
    public PendingTotals {
      units = Map.copyOf(units);
    }
  }
}

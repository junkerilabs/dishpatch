package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;
import org.springframework.stereotype.Component;

/**
 * Takes a customer out of their orders when they delete their account (KAN-69). Amounts, items,
 * times and the delivery's city, region and postal code stay: the restaurant's books and its sales
 * tax need them.
 */
@Component
public class CustomerOrderRows {

  private static final String COUNT_OPEN =
      """
      SELECT count(*) FROM orders
      WHERE tenant_id = :tenantId
        AND (customer_id = :userId OR guest_email = :email)
        AND status NOT IN ('PICKED_UP', 'DELIVERED', 'SERVED', 'CANCELLED')
      """;

  private static final String DELIVERIES =
      """
      SELECT id FROM orders
      WHERE tenant_id = :tenantId
        AND (customer_id = :userId OR guest_email = :email)
        AND delivery_line1 IS NOT NULL
      """;

  // Before the orders, which are found by the email this removes from them.
  private static final String ERASE_LINES =
      """
      UPDATE order_items SET special_instructions = NULL
      WHERE tenant_id = :tenantId
        AND special_instructions IS NOT NULL
        AND order_id IN (
          SELECT o.id FROM orders o
          WHERE o.tenant_id = order_items.tenant_id
            AND (o.customer_id = :userId OR o.guest_email = :email))
      """;

  // The phone number that marks an erased guest also goes where a walk-in gave none (KAN-367).
  private static final String ERASE_ORDERS =
      """
      UPDATE orders
      SET guest_name = CASE WHEN guest_name IS NULL THEN NULL ELSE :name END,
          guest_email = CASE WHEN guest_email IS NULL THEN NULL ELSE :erasedEmail END,
          guest_phone = CASE WHEN guest_email IS NULL THEN NULL ELSE :phone END,
          special_instructions = NULL,
          label = NULL,
          delivery_line1 = CASE WHEN delivery_line1 IS NULL THEN NULL ELSE :street END,
          delivery_line2 = NULL,
          delivery_instructions = NULL,
          version = version + 1
      WHERE tenant_id = :tenantId
        AND (customer_id = :userId OR guest_email = :email)
      """;

  private final TenantJdbc jdbc;

  CustomerOrderRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Whether the kitchen or a driver still needs to know who an order is for.
   *
   * @param customer the customer
   * @return true while one of their orders is neither finished nor cancelled
   */
  public boolean hasOpenOrder(CustomerIdentity customer) {
    return of(COUNT_OPEN, customer).query(Long.class).single() > 0;
  }

  /**
   * The customer's orders that went to an address.
   *
   * @param customer the customer
   * @return the order ids; none once {@link #erase} ran
   */
  public List<UUID> deliveries(CustomerIdentity customer) {
    return of(DELIVERIES, customer).query(UUID.class).list();
  }

  /**
   * Removes who the customer's orders were for and what they wrote on them.
   *
   * @param customer the customer
   */
  public void erase(CustomerIdentity customer) {
    of(ERASE_LINES, customer).update();
    of(ERASE_ORDERS, customer)
        .param("name", CustomerIdentity.ERASED_NAME)
        .param("erasedEmail", customer.erasedEmail())
        .param("phone", CustomerIdentity.ERASED_PHONE)
        .param("street", CustomerIdentity.ERASED_TEXT)
        .update();
  }

  private StatementSpec of(String sql, CustomerIdentity customer) {
    return jdbc.sql(sql).param("userId", customer.userId()).param("email", customer.email());
  }
}

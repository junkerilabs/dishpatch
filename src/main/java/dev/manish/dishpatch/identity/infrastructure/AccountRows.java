package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** A customer's own rows beside the account itself, for its export and deletion (KAN-69). */
@Component
public class AccountRows {

  private static final String ADDRESSES =
      """
      SELECT label AS "label", line1 AS "line1", line2 AS "line2", city AS "city",
             region AS "region", postal_code AS "postalCode", country_code AS "countryCode",
             instructions AS "instructions", is_default AS "defaultAddress"
      FROM customer_addresses
      WHERE tenant_id = :tenantId AND user_id = :userId
      ORDER BY created_at, id
      """;

  private static final String DELETE_ADDRESSES =
      "DELETE FROM customer_addresses WHERE tenant_id = :tenantId AND user_id = :userId";

  private static final String DELETE_EMAIL_CHANGES =
      "DELETE FROM email_changes WHERE tenant_id = :tenantId AND user_id = :userId";

  private final TenantJdbc jdbc;

  AccountRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The customer's saved addresses; there is a cap on how many one customer saves.
   *
   * @param userId the customer
   * @return each address as the API names its parts, oldest first
   */
  public List<Map<String, Object>> addresses(UUID userId) {
    return jdbc.sql(ADDRESSES).param("userId", userId).query().listOfRows();
  }

  /**
   * Deletes the customer's saved addresses and the old and new addresses of their email changes.
   *
   * @param userId the customer
   */
  public void delete(UUID userId) {
    jdbc.sql(DELETE_ADDRESSES).param("userId", userId).update();
    jdbc.sql(DELETE_EMAIL_CHANGES).param("userId", userId).update();
  }
}

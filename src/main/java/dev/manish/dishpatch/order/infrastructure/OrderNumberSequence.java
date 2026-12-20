package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.LocalDate;
import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Gives out a location's next order number with one atomic statement: the first order creates the
 * location's row, every later one raises it, and PostgreSQL's row lock makes concurrent orders wait
 * for each other, so no number is given twice. Run it inside the order transaction, so a
 * rolled-back order also gives its number back.
 */
@Component
public class OrderNumberSequence {

  // The location is read from locations, so a location of another tenant, or none, gives no row.
  private static final String NEXT =
      """
      INSERT INTO order_number_sequences AS s
             (id, tenant_id, location_id, last_number, last_issued_on)
      SELECT :id, l.tenant_id, l.id, 1, :today
        FROM locations l
       WHERE l.tenant_id = :tenantId AND l.id = :locationId
      ON CONFLICT (tenant_id, location_id) DO UPDATE
         SET last_number = CASE
                 WHEN :resetsDaily AND s.last_issued_on <> EXCLUDED.last_issued_on THEN 1
                 ELSE s.last_number + 1
             END,
             last_issued_on = EXCLUDED.last_issued_on
      RETURNING s.last_number
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the sequence.
   *
   * @param jdbc SQL for the current tenant
   */
  public OrderNumberSequence(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The next number at a location.
   *
   * @param locationId the location
   * @param today the location's local date
   * @param resetsDaily whether numbering starts again at 1 on a new local date
   * @return the number, or empty when the current tenant has no such location
   */
  public OptionalLong next(UUID locationId, LocalDate today, boolean resetsDaily) {
    return jdbc.sql(NEXT)
        .param("id", UUID.randomUUID())
        .param("locationId", locationId)
        .param("today", today)
        .param("resetsDaily", resetsDaily)
        .query(Long.class)
        .optional()
        .map(OptionalLong::of)
        .orElseGet(OptionalLong::empty);
  }
}

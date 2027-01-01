package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

/** What staff wrote down about callers, and how often a number ordered. */
@Repository
public class PhoneCustomerRows {

  private static final String SAVE =
      """
      INSERT INTO phone_customers (id, tenant_id, location_id, phone, name, note)
      SELECT :id, l.tenant_id, l.id, :phone, :name, :note
        FROM locations l WHERE l.tenant_id = :tenantId AND l.id = :locationId
      ON CONFLICT (tenant_id, location_id, phone) DO UPDATE
         SET name = EXCLUDED.name, note = EXCLUDED.note
      """;

  private static final String NOTE =
      """
      SELECT note FROM phone_customers
       WHERE tenant_id = :tenantId AND location_id = :locationId AND phone = :phone
         AND note IS NOT NULL
      """;

  // Only sales count, as on the customer pages (CustomerQueries).
  private static final String ORDERED =
      """
      SELECT count(*) AS orders,
             count(*) FILTER (WHERE placed_at >= :lately) AS lately,
             min(placed_at) AS first_order_at
        FROM orders
       WHERE tenant_id = :tenantId AND location_id = :locationId AND guest_phone = :phone
         AND status <> 'CANCELLED'
         AND NOT (payment_method = 'ONLINE' AND payment_status IN ('PENDING', 'FAILED'))
      """;

  private static final String SAVED =
      "SELECT phone, name, note FROM phone_customers"
          + " WHERE tenant_id = :tenantId AND phone IN (:phones) ORDER BY phone, id";

  private static final String ERASE =
      "DELETE FROM phone_customers WHERE tenant_id = :tenantId AND phone IN (:phones)";

  private static final String LOCATION_ID = "locationId";
  private static final String PHONE = "phone";
  private static final String PHONES = "phones";

  private final TenantJdbc jdbc;

  PhoneCustomerRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Saves who a number belongs to, over what was saved before.
   *
   * @param locationId the location
   * @param phone the number
   * @param name the name
   * @param note what else to know, or empty
   */
  public void save(UUID locationId, String phone, String name, Optional<String> note) {
    jdbc.sql(SAVE)
        .param("id", UUID.randomUUID())
        .param(LOCATION_ID, locationId)
        .param(PHONE, phone)
        .param("name", name)
        .param("note", note.orElse(null), Types.VARCHAR)
        .update();
  }

  /**
   * What staff wrote down about a number.
   *
   * @param locationId the location
   * @param phone the number
   * @return the note
   */
  public Optional<String> note(UUID locationId, String phone) {
    return jdbc.sql(NOTE)
        .param(LOCATION_ID, locationId)
        .param(PHONE, phone)
        .query(String.class)
        .optional();
  }

  /**
   * How often a number ordered.
   *
   * @param locationId the location
   * @param phone the number
   * @param lately from when an order counts as lately
   * @return the counts
   */
  public Ordered ordered(UUID locationId, String phone, Instant lately) {
    return jdbc.sql(ORDERED)
        .param(LOCATION_ID, locationId)
        .param(PHONE, phone)
        .param("lately", Timestamp.from(lately))
        .query((row, number) ->
            new Ordered(
                row.getInt("orders"),
                row.getInt("lately"),
                Optional.ofNullable(row.getTimestamp("first_order_at")).map(Timestamp::toInstant)))
        .single();
  }

  /**
   * What staff wrote down about some numbers, at every location.
   *
   * @param phones the numbers, at least one
   * @return what they wrote
   */
  @BoundedResult("one for each number of one person, at each location")
  public List<SavedCaller> saved(List<String> phones) {
    return jdbc.sql(SAVED)
        .param(PHONES, phones)
        .query((row, number) ->
            new SavedCaller(row.getString(PHONE), row.getString("name"), row.getString("note")))
        .list();
  }

  /**
   * Deletes what staff wrote down about some numbers, at every location.
   *
   * @param phones the numbers, at least one
   */
  public void erase(List<String> phones) {
    jdbc.sql(ERASE).param(PHONES, phones).update();
  }

  /**
   * How often a number ordered.
   *
   * @param orders how many orders count as sales
   * @param lately how many of them were placed lately
   * @param firstOrderAt when the first was
   */
  public record Ordered(int orders, int lately, Optional<Instant> firstOrderAt) {}

  /**
   * What staff wrote down about a number.
   *
   * @param phone the number
   * @param name the name
   * @param note what else to know, or null
   */
  public record SavedCaller(String phone, String name, String note) {

    /** Leaves the person out of logs. */
    @Override
    public String toString() {
      return "SavedCaller[]";
    }
  }
}

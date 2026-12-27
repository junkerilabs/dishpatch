package dev.manish.dishpatch.reservation.infrastructure;

import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;
import org.springframework.stereotype.Component;

/** A customer's bookings for their account's export and deletion (KAN-69). */
@Component
public class CustomerReservationRows {

  private static final String LIST =
      """
      SELECT id AS "id", location_id AS "locationId", status AS "status",
             party_size AS "partySize", starts_at AS "startsAt", guest_name AS "guestName",
             guest_email AS "guestEmail", guest_phone AS "guestPhone", note AS "note"
      FROM reservations
      WHERE tenant_id = :tenantId AND (customer_id = :userId OR guest_email = :email)
      ORDER BY starts_at DESC, id
      LIMIT 2000
      """;

  private static final String COUNT_COMING =
      """
      SELECT count(*) FROM reservations
      WHERE tenant_id = :tenantId AND (customer_id = :userId OR guest_email = :email)
        AND status = 'BOOKED' AND starts_at > :now
      """;

  private static final String ERASE =
      """
      UPDATE reservations
      SET guest_name = :name, guest_email = :erasedEmail, guest_phone = :phone, note = '',
          version = version + 1
      WHERE tenant_id = :tenantId AND (customer_id = :userId OR guest_email = :email)
      """;

  private final TenantJdbc jdbc;

  CustomerReservationRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The customer's bookings, latest first.
   *
   * @param customer the customer
   * @return the bookings, at most two thousand
   */
  public List<Map<String, Object>> list(CustomerIdentity customer) {
    return of(LIST, customer).query().listOfRows();
  }

  /**
   * Whether a table is still held for the customer.
   *
   * @param customer the customer
   * @param now the time now
   * @return true while a booking of theirs is coming up
   */
  public boolean hasComing(CustomerIdentity customer, Instant now) {
    return of(COUNT_COMING, customer)
            .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
            .query(Long.class)
            .single()
        > 0;
  }

  /**
   * Removes who the customer's bookings were for and what they wrote.
   *
   * @param customer the customer
   */
  public void erase(CustomerIdentity customer) {
    of(ERASE, customer)
        .param("name", CustomerIdentity.ERASED_NAME)
        .param("erasedEmail", customer.erasedEmail())
        .param("phone", CustomerIdentity.ERASED_PHONE)
        .update();
  }

  private StatementSpec of(String sql, CustomerIdentity customer) {
    return jdbc.sql(sql).param("userId", customer.userId()).param("email", customer.email());
  }
}

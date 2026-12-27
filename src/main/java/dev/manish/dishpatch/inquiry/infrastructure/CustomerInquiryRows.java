package dev.manish.dishpatch.inquiry.infrastructure;

import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * What a customer wrote to the restaurant, for their account's export and deletion (KAN-69). These
 * forms take no sign-in, so the rows are found by the email.
 */
@Component
public class CustomerInquiryRows {

  private static final String CATERING =
      """
      SELECT id AS "id", location_id AS "locationId", status AS "status", event_at AS "eventAt",
             guests AS "guests", guest_name AS "guestName", guest_email AS "guestEmail",
             guest_phone AS "guestPhone", message AS "message", received_at AS "receivedAt"
      FROM catering_inquiries
      WHERE tenant_id = :tenantId AND guest_email = :email
      ORDER BY received_at DESC, id
      LIMIT 2000
      """;

  private static final String MESSAGES =
      """
      SELECT id AS "id", location_id AS "locationId", subject AS "subject",
             message AS "message", guest_name AS "guestName", guest_email AS "guestEmail",
             guest_phone AS "guestPhone", received_at AS "receivedAt"
      FROM contact_messages
      WHERE tenant_id = :tenantId AND guest_email = :email
      ORDER BY received_at DESC, id
      LIMIT 2000
      """;

  private static final String ERASE_CATERING =
      """
      UPDATE catering_inquiries
      SET guest_name = :name, guest_email = :erasedEmail, guest_phone = :phone, message = :text,
          version = version + 1
      WHERE tenant_id = :tenantId AND guest_email = :email
      """;

  private static final String DELETE_MESSAGES =
      "DELETE FROM contact_messages WHERE tenant_id = :tenantId AND guest_email = :email";

  private final TenantJdbc jdbc;

  CustomerInquiryRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The customer's catering inquiries, newest first.
   *
   * @param email the customer's email
   * @return the inquiries, at most two thousand
   */
  public List<Map<String, Object>> catering(String email) {
    return jdbc.sql(CATERING).param("email", email).query().listOfRows();
  }

  /**
   * The customer's messages from the contact page, newest first.
   *
   * @param email the customer's email
   * @return the messages, at most two thousand
   */
  public List<Map<String, Object>> messages(String email) {
    return jdbc.sql(MESSAGES).param("email", email).query().listOfRows();
  }

  /**
   * Removes who sent the inquiries and what they wrote, and deletes the messages.
   *
   * @param customer the customer
   */
  public void erase(CustomerIdentity customer) {
    jdbc.sql(ERASE_CATERING)
        .param("email", customer.email())
        .param("name", CustomerIdentity.ERASED_NAME)
        .param("erasedEmail", customer.erasedEmail())
        .param("phone", CustomerIdentity.ERASED_PHONE)
        .param("text", CustomerIdentity.ERASED_TEXT)
        .update();
    jdbc.sql(DELETE_MESSAGES).param("email", customer.email()).update();
  }
}

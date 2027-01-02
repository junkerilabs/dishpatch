package dev.manish.dishpatch.marketing.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** The automatic emails one guest got, for their export and deletion. */
@Component
public class GuestSends {

  private final TenantJdbc jdbc;

  /**
   * Creates the reader.
   *
   * @param jdbc runs the SQL in the current tenant
   */
  GuestSends(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * What a guest got, newest first.
   *
   * @param email their address in lower case
   * @return the emails
   */
  public List<Map<String, Object>> of(String email) {
    return jdbc.sql(
            """
            SELECT kind AS "kind", sent_at AS "sentAt", offer AS "offer", code AS "code",
                   offer_ends AS "offerEnds"
              FROM automatic_email_sends
             WHERE tenant_id = :tenantId AND email = :email AND status = 'SENT'
             ORDER BY sent_at DESC, id DESC
             FETCH FIRST 1000 ROWS ONLY
            """)
        .param("email", email)
        .query()
        .listOfRows();
  }

  /**
   * Takes a guest's address off what they got, which stays for the restaurant's results. What was
   * still planned for them no longer goes out.
   *
   * @param email their address in lower case
   * @param instead what stands for it
   */
  public void forget(String email, String instead) {
    jdbc.sql(
            """
            UPDATE automatic_email_sends
               SET email = :instead,
                   birthday = NULL,
                   status = CASE WHEN status = 'PLANNED' THEN 'DROPPED' ELSE status END,
                   version = version + 1
             WHERE tenant_id = :tenantId AND email = :email
            """)
        .param("email", email)
        .param("instead", instead)
        .update();
  }
}

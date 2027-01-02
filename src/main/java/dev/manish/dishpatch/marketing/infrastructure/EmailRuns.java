package dev.manish.dishpatch.marketing.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** The days on which the restaurant's guests were picked (KAN-515). */
@Component
public class EmailRuns {

  private final TenantJdbc jdbc;

  /**
   * Creates the store.
   *
   * @param jdbc runs the SQL in the current tenant
   */
  EmailRuns(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Takes a day. Call it in the transaction that plans the day's emails: a second run at the same
   * moment waits for the first and then fails on the unique key, which plans nothing.
   *
   * @param locationId the location whose clock the day follows
   * @param day the restaurant's day
   * @return false when the day was done before
   */
  public boolean take(UUID locationId, LocalDate day) {
    return jdbc.sql(
                """
                INSERT INTO automatic_email_runs (id, tenant_id, run_on)
                SELECT :id, l.tenant_id, :day
                  FROM location_directory l
                 WHERE l.tenant_id = :tenantId
                   AND l.location_id = :locationId
                   AND NOT EXISTS (SELECT 1
                                     FROM automatic_email_runs r
                                    WHERE r.tenant_id = :tenantId
                                      AND r.run_on = :day)
                """)
            .param("id", UUID.randomUUID())
            .param("locationId", locationId)
            .param("day", day)
            .update()
        == 1;
  }
}

package dev.manish.dishpatch.printing.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Keeps the claims of a location's printers in step with the broker it uses (KAN-410). A claim
 * counts only on the broker its code was printed through, and a foreign key refuses any other. Both
 * methods belong in the transaction that switches the broker.
 */
@Component
public class PrinterClaims {

  private final TenantJdbc jdbc;

  /**
   * Creates the component.
   *
   * @param jdbc runs the updates for the current tenant
   */
  public PrinterClaims(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Takes the claims made on the platform's broker, and the codes waiting to be typed in, along to
   * the location's own broker, so its printers stay claimed there and nowhere else.
   *
   * @param locationId the location
   * @param ownBrokerId the location's own broker, already saved
   */
  public void moveToOwnBroker(UUID locationId, UUID ownBrokerId) {
    jdbc.sql(
            """
            update printers
               set claim_broker_id = :ownBrokerId
             where tenant_id = :tenantId
               and location_id = :locationId
               and claim_broker_id is null
               and (claimed_at is not null or claim_code_hash is not null)
            """)
        .param("ownBrokerId", ownBrokerId)
        .param("locationId", locationId)
        .update();
  }

  /**
   * Ends every claim that belongs to the location's own broker, before that broker is removed. The
   * printers start over as if just added, status included.
   *
   * @param locationId the location
   */
  public void endOnOwnBroker(UUID locationId) {
    jdbc.sql(
            """
            update printers
               set claimed_at = null,
                   claim_code_hash = null,
                   claim_code_expires_at = null,
                   claim_attempts = 0,
                   claim_broker_id = null,
                   last_seen_at = null,
                   last_state = null,
                   signed_off = false,
                   reports_on_own_topics = false
             where tenant_id = :tenantId
               and location_id = :locationId
               and claim_broker_id is not null
            """)
        .param("locationId", locationId)
        .update();
  }
}

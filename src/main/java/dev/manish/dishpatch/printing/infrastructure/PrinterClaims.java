package dev.manish.dishpatch.printing.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Keeps the claims of a location's printers in step with the broker it uses (KAN-410). A claim
 * counts only on the broker its code was printed through, and a foreign key refuses any other.
 * {@link #moveToOwnBroker} and {@link #endOnOwnBroker} belong in the transaction that switches the
 * broker.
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

  /**
   * Ends the codes waiting to be typed in for a CPU id at every location that prints through the
   * platform's broker. It waits for a claim that is being made, and leaves claimed printers alone.
   * It spans tenants, so it runs only with none bound.
   *
   * @param cpuId the printer's CPU id
   * @return how many unclaimed printers with this CPU id those locations have
   */
  public int endWaitingCodes(String cpuId) {
    return jdbc.acrossTenants(
            """
            update printers
               set claim_code_hash = null,
                   claim_code_expires_at = null,
                   claim_attempts = 0
             where cpu_id = :cpuId
               and claimed_at is null
               and not exists (select 1 from location_brokers b
                                where b.location_id = printers.location_id)
            """)
        .param("cpuId", cpuId)
        .update();
  }

  /**
   * Whether a location that prints through the platform's broker has claimed the CPU id. A claim at
   * a location with its own broker was made through that broker and says nothing here. It spans
   * tenants, so it runs only with none bound.
   *
   * @param cpuId the printer's CPU id
   * @return true when it is claimed
   */
  public boolean isClaimedOnPlatform(String cpuId) {
    return jdbc.acrossTenants(
                """
                select count(*) from printers p
                 where p.cpu_id = :cpuId
                   and p.claimed_at is not null
                   and not exists (select 1 from location_brokers b
                                    where b.location_id = p.location_id)
                """)
            .param("cpuId", cpuId)
            .query(Long.class)
            .single()
        > 0;
  }
}

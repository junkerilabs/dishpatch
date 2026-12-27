package dev.manish.dishpatch.printing.infrastructure;

import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterMessage;
import dev.manish.dishpatch.printing.domain.PrinterState;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Records each message a printer sends on its row: when it was seen and its status. One indexed
 * single-row update per message; a printer no tenant has added changes nothing.
 *
 * <p>A message counts only when it comes from the broker the printer's location uses: the
 * platform's, or the location's own (KAN-210). A restaurant controls what is sent on its own
 * broker, so without this it could change the status of another restaurant's printers.
 */
@Component
public class PrinterSightings {

  /** Stands for the platform's broker where a location's own is named by the location's id. */
  public static final UUID PLATFORM_BROKER = new UUID(0, 0);

  private static final String FROM_ITS_OWN_BROKER =
      """
      cpu_id = :cpuId
      and claimed_at is not null
      and coalesce(
            (select b.location_id
               from location_brokers b
              where b.location_id = printers.location_id
                and b.tenant_id = printers.tenant_id),
            :platform) = :broker
      """;

  private final TenantJdbc jdbc;
  private final Clock clock;

  /**
   * Creates the recorder with the system clock.
   *
   * @param jdbc runs the update, which spans tenants because a message names only the printer
   */
  @Autowired
  public PrinterSightings(TenantJdbc jdbc) {
    this(jdbc, Clock.systemUTC());
  }

  /** Creates the recorder with a clock that tests control. */
  PrinterSightings(TenantJdbc jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  /**
   * Records a message from a claimed printer; an unclaimed row is never updated, so it never shows
   * whether the printer exists (KAN-269). An offline message marks the printer offline at once; any
   * other message marks it seen now and keeps its status, unless the status is missing or garbled.
   *
   * @param message the message
   * @param broker the broker it came from: {@link #PLATFORM_BROKER}, or the id of the location
   *     whose own broker it is
   */
  public void record(PrinterMessage message, UUID broker) {
    String cpuId = Printer.cpuIdOf(message.printerId());
    if (message.type() == PrinterMessage.Type.OFFLINE) {
      jdbc.acrossTenants(
              "update printers set signed_off = true where %s".formatted(FROM_ITS_OWN_BROKER))
          .param("cpuId", cpuId)
          .param("broker", broker)
          .param("platform", PLATFORM_BROKER)
          .update();
      return;
    }
    String state = PrinterState.isWellFormed(message.state()) ? message.state() : null;
    jdbc.acrossTenants(
            """
            update printers
               set last_seen_at = :seenAt,
                   last_state = coalesce(:state, last_state),
                   signed_off = false
             where %s
            """
                .formatted(FROM_ITS_OWN_BROKER))
        .param("seenAt", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
        .param("state", state)
        .param("cpuId", cpuId)
        .param("broker", broker)
        .param("platform", PLATFORM_BROKER)
        .update();
  }

  /**
   * Whether a CPU id belongs to a claimed printer that uses a broker, of any tenant; the message
   * gate caches the answer (KAN-272), so this read runs only for ids it has not seen recently.
   *
   * @param cpuId the printer id, as {@link Printer#cpuIdOf} normalises it
   * @param broker the broker, as in {@link #record}
   */
  public boolean isClaimed(String cpuId, UUID broker) {
    return jdbc.acrossTenants(
            "select exists(select 1 from printers where %s)".formatted(FROM_ITS_OWN_BROKER))
        .param("cpuId", cpuId)
        .param("broker", broker)
        .param("platform", PLATFORM_BROKER)
        .query(Boolean.class)
        .single();
  }
}

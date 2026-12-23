package dev.manish.dishpatch.printing.infrastructure;

import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterMessage;
import dev.manish.dishpatch.printing.domain.PrinterState;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Records each message a printer sends on its row: when it was seen and its status. One indexed
 * single-row update per message; a printer no tenant has added changes nothing.
 */
@Component
public class PrinterSightings {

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
   */
  public void record(PrinterMessage message) {
    String cpuId = Printer.cpuIdOf(message.printerId());
    if (message.type() == PrinterMessage.Type.OFFLINE) {
      jdbc.acrossTenants(
              "update printers set signed_off = true where cpu_id = :cpuId and claimed_at is not"
                  + " null")
          .param("cpuId", cpuId)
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
             where cpu_id = :cpuId
               and claimed_at is not null
            """)
        .param("seenAt", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
        .param("state", state)
        .param("cpuId", cpuId)
        .update();
  }

  /**
   * Whether a CPU id belongs to a claimed printer of any tenant; the message gate caches the answer
   * (KAN-272), so this read runs only for ids it has not seen recently.
   *
   * @param cpuId the printer id, as {@link Printer#cpuIdOf} normalises it
   */
  public boolean isClaimed(String cpuId) {
    return jdbc.acrossTenants(
            """
            select exists(
              select 1 from printers where cpu_id = :cpuId and claimed_at is not null)
            """)
        .param("cpuId", cpuId)
        .query(Boolean.class)
        .single();
  }
}

package dev.manish.dishpatch.printing.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;

/**
 * That a printer prints what a kitchen station makes (KAN-389).
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "printer_stations")
public class PrinterStation extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID printerId;

  @Column(nullable = false, updatable = false)
  private UUID stationId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected PrinterStation() {}

  /**
   * A station of a printer.
   *
   * @param printerId the printer
   * @param stationId the station
   */
  public PrinterStation(UUID printerId, UUID stationId) {
    this.printerId = Objects.requireNonNull(printerId, "printerId");
    this.stationId = Objects.requireNonNull(stationId, "stationId");
  }

  /**
   * The printer.
   *
   * @return the printer id
   */
  public UUID getPrinterId() {
    return printerId;
  }

  /**
   * The station.
   *
   * @return the station id
   */
  public UUID getStationId() {
    return stationId;
  }
}

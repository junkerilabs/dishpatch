package dev.manish.dishpatch.printing.infrastructure;

import dev.manish.dishpatch.printing.domain.PrinterStation;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves which stations the current tenant's printers print for. */
public interface PrinterStationRepository extends Repository<PrinterStation, UUID> {

  /**
   * Saves a station of a printer.
   *
   * @param station the station
   * @return the saved row
   */
  PrinterStation save(PrinterStation station);

  /**
   * Takes a station from a printer.
   *
   * @param station the station
   */
  void delete(PrinterStation station);

  /** Writes what was saved and removed now. */
  void flush();

  /**
   * The stations of some printers, removed ones included.
   *
   * @param printerIds the printers
   * @return the rows
   */
  @BoundedResult("one location's printers, each with at most the stations its kitchen ever had")
  List<PrinterStation> findByPrinterIdIn(Collection<UUID> printerIds);
}

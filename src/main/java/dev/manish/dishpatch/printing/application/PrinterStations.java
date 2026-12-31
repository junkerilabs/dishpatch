package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.menu.KitchenRouting;
import dev.manish.dishpatch.menu.KitchenRouting.Station;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterRole;
import dev.manish.dishpatch.printing.domain.PrinterStation;
import dev.manish.dishpatch.printing.domain.PrintingErrorCode;
import dev.manish.dishpatch.printing.domain.StationPrinters;
import dev.manish.dishpatch.printing.infrastructure.PrinterStationRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Which kitchen stations each printer prints for (KAN-389). A station the restaurant removed counts
 * for nothing here, so a printer that had only that one prints whole orders again.
 */
@Service
public class PrinterStations {

  private final PrinterStationRepository rows;
  private final KitchenRouting kitchen;

  PrinterStations(PrinterStationRepository rows, KitchenRouting kitchen) {
    this.rows = rows;
    this.kitchen = kitchen;
  }

  /**
   * The stations of some printers of a location.
   *
   * @param locationId the location
   * @param printers its printers
   * @return the stations each prints for
   */
  @Transactional(readOnly = true)
  public StationPrinters of(UUID locationId, List<Printer> printers) {
    List<PrinterStation> assigned =
        printers.isEmpty()
            ? List.of()
            : rows.findByPrinterIdIn(printers.stream().map(Printer::getId).toList());
    if (assigned.isEmpty()) {
      return StationPrinters.NONE;
    }
    List<UUID> stations = stationsAt(locationId);
    Map<UUID, Set<UUID>> stationsOf =
        assigned.stream()
            .collect(
                Collectors.groupingBy(
                    PrinterStation::getPrinterId,
                    Collectors.mapping(PrinterStation::getStationId, Collectors.toSet())));
    Map<UUID, List<UUID>> byPrinter = new HashMap<>();
    stationsOf.forEach((printer, ids) -> {
      List<UUID> current = stations.stream().filter(ids::contains).toList();
      if (!current.isEmpty()) {
        byPrinter.put(printer, current);
      }
    });
    return new StationPrinters(new HashSet<>(stations), byPrinter);
  }

  /**
   * Replaces the stations a printer prints for. Runs in the caller's transaction, which holds the
   * printer's row.
   *
   * @param printer a kitchen printer
   * @param stationIds the stations, or none for whole orders
   * @throws DomainException with {@link PrintingErrorCode#PRINTER_STATIONS_INVALID} when the
   *     printer prints receipts or its location has no such station
   */
  void assign(Printer printer, Set<UUID> stationIds) {
    if (!stationIds.isEmpty() && printer.getRole() != PrinterRole.KITCHEN) {
      throw invalid("Only a kitchen printer prints for stations.");
    }
    if (!new HashSet<>(stationsAt(printer.getLocationId())).containsAll(stationIds)) {
      throw invalid("This location's kitchen has no such station.");
    }
    Set<UUID> missing = new HashSet<>(stationIds);
    for (PrinterStation row : rows.findByPrinterIdIn(List.of(printer.getId()))) {
      if (!missing.remove(row.getStationId())) {
        rows.delete(row);
      }
    }
    missing.forEach(station -> rows.save(new PrinterStation(printer.getId(), station)));
    rows.flush();
  }

  private List<UUID> stationsAt(UUID locationId) {
    return kitchen.stationsAt(locationId).stream().map(Station::id).toList();
  }

  private static DomainException invalid(String detail) {
    return new DomainException(PrintingErrorCode.PRINTER_STATIONS_INVALID, detail);
  }
}

package dev.manish.dishpatch.printing.domain;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Which kitchen stations a location's printers print for (KAN-389).
 *
 * @param stations the stations the location's kitchen has now
 * @param byPrinter the stations of each printer that has any, in the kitchen's order; a printer
 *     that is not here prints whole orders
 */
public record StationPrinters(Set<UUID> stations, Map<UUID, List<UUID>> byPrinter) {

  /** Every printer prints whole orders. */
  public static final StationPrinters NONE = new StationPrinters(Set.of(), Map.of());

  /** Copies both. */
  public StationPrinters {
    stations = Set.copyOf(stations);
    byPrinter = Map.copyOf(byPrinter);
  }

  /**
   * The stations a printer prints for.
   *
   * @param printerId the printer
   * @return the stations, or none for a printer that prints whole orders
   */
  public List<UUID> of(UUID printerId) {
    return byPrinter.getOrDefault(printerId, List.of());
  }
}

package dev.manish.dishpatch.printing.domain;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The part of an order that a station's kitchen ticket prints (KAN-389).
 *
 * @param stationNames the stations it is for, such as "Grill, Fryer"; empty when they make nothing
 *     of it
 * @param items what they make
 * @param strays dishes that no printer has as its own
 * @param removed what staff last took off the order of all these, so nobody makes it
 */
public record StationPart(
    String stationNames,
    List<PrintableItem> items,
    List<Stray> strays,
    List<PrintableItem> removed) {

  /** Copies the lists. */
  public StationPart {
    items = List.copyOf(items);
    strays = List.copyOf(strays);
    removed = List.copyOf(removed);
  }

  /**
   * Dishes that would be on no ticket, so other stations' tickets have them too.
   *
   * @param stationName the station that makes them, which has no printer; empty when none does
   * @param items the dishes
   */
  public record Stray(Optional<String> stationName, List<PrintableItem> items) {

    /** Copies the items. */
    public Stray {
      items = List.copyOf(items);
    }
  }

  /**
   * Whether staff's last change to the order was about any dish on the ticket.
   *
   * @return true when one was added, changed or taken off
   */
  public boolean isChanged() {
    return !removed.isEmpty()
        || Stream.concat(items.stream(), strays.stream().flatMap(stray -> stray.items().stream()))
            .anyMatch(item -> !item.change().isEmpty());
  }

  /**
   * Every station with a dish on the ticket.
   *
   * @return their names, such as "Grill, Fryer", or empty when no station makes any of it
   */
  public String allStationNames() {
    return Stream.concat(
            Stream.of(stationNames).filter(names -> !names.isEmpty()),
            strays.stream().flatMap(stray -> stray.stationName().stream()))
        .collect(Collectors.joining(", "));
  }
}

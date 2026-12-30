package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.menu.KitchenRouting.Station;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.StationPart;
import dev.manish.dishpatch.printing.domain.StationPrinters;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * An order's kitchen tickets, divided among the printers of its stations (KAN-389).
 *
 * <p>A printer without stations prints the whole order. A printer with stations prints what they
 * make, and nothing of an order they make nothing of. While no printer prints whole orders, a dish
 * that no station makes would be lost, so every station's printer adds it under a heading of its
 * own. A dish whose station has no printer is not added anywhere: that station has a screen, and
 * the order's print jobs say that its part did not print.
 *
 * @param tickets what each printer prints
 * @param withoutPrinter the stations whose part no printer prints, such as "Fryer", or empty
 */
record StationTickets(List<Ticket> tickets, Optional<String> withoutPrinter) {

  /**
   * What one printer prints.
   *
   * @param printer the printer
   * @param part its part of the order, or empty for the whole order
   */
  record Ticket(Printer printer, Optional<StationPart> part) {}

  /**
   * Divides a new order, or one printed again in full.
   *
   * @param order the order
   * @param kitchen the printers that print kitchen tickets
   * @param stations which stations each of them prints for
   * @return the tickets
   */
  static StationTickets ofOrder(OrderView order, List<Printer> kitchen, StationPrinters stations) {
    boolean wholeSomewhere =
        kitchen.stream().anyMatch(printer -> stations.of(printer.getId()).isEmpty());
    List<OrderView.Line> loose =
        wholeSomewhere
            ? List.of()
            : lines(order, station -> station.isEmpty() || !isCurrent(station.get(), stations));
    List<Ticket> tickets = new ArrayList<>();
    for (Printer printer : kitchen) {
      List<UUID> its = stations.of(printer.getId());
      if (its.isEmpty()) {
        tickets.add(new Ticket(printer, Optional.empty()));
        continue;
      }
      List<OrderView.Line> made =
          lines(order, station -> station.filter(one -> its.contains(one.id())).isPresent());
      if (!made.isEmpty() || !loose.isEmpty()) {
        tickets.add(new Ticket(printer, Optional.of(part(made, loose))));
      }
    }
    Set<UUID> printed =
        stations.byPrinter().values().stream().flatMap(List::stream).collect(Collectors.toSet());
    String missed =
        wholeSomewhere
            ? ""
            : names(
                lines(
                    order,
                    station ->
                        station
                            .filter(one -> isCurrent(one, stations) && !printed.contains(one.id()))
                            .isPresent()));
    return new StationTickets(tickets, Optional.of(missed).filter(names -> !names.isEmpty()));
  }

  /**
   * One station's part, to print it again: on that station's printers, or on those that print whole
   * orders when it has none.
   *
   * @param order the order, which has something of the station
   * @param stationId the station
   * @param kitchen the printers that print kitchen tickets
   * @param stations which stations each of them prints for
   * @return the tickets
   */
  static StationTickets ofStation(
      OrderView order, UUID stationId, List<Printer> kitchen, StationPrinters stations) {
    StationPart part =
        part(
            lines(order, station -> station.filter(one -> one.id().equals(stationId)).isPresent()),
            List.of());
    List<Printer> its =
        kitchen.stream()
            .filter(printer -> stations.of(printer.getId()).contains(stationId))
            .toList();
    List<Printer> chosen =
        its.isEmpty()
            ? kitchen.stream().filter(printer -> stations.of(printer.getId()).isEmpty()).toList()
            : its;
    return new StationTickets(
        chosen.stream().map(printer -> new Ticket(printer, Optional.of(part))).toList(),
        chosen.isEmpty() ? Optional.of(part.stationNames()) : Optional.empty());
  }

  private static boolean isCurrent(Station station, StationPrinters stations) {
    return stations.stations().contains(station.id());
  }

  private static List<OrderView.Line> lines(OrderView order, Predicate<Optional<Station>> madeAt) {
    return order.lines().stream().filter(line -> madeAt.test(line.station())).toList();
  }

  private static StationPart part(List<OrderView.Line> made, List<OrderView.Line> loose) {
    return new StationPart(
        names(made),
        made.stream().map(OrderDocuments::item).toList(),
        loose.stream().map(OrderDocuments::item).toList());
  }

  private static String names(List<OrderView.Line> lines) {
    return lines.stream()
        .flatMap(line -> line.station().stream())
        .map(Station::name)
        .distinct()
        .collect(Collectors.joining(", "));
  }
}

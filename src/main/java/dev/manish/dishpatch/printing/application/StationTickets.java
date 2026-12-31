package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.menu.KitchenRouting.Station;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.printing.domain.PrintableItem;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.StationPart;
import dev.manish.dishpatch.printing.domain.StationPart.Stray;
import dev.manish.dishpatch.printing.domain.StationPrinters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * An order's kitchen tickets, divided among the printers of its stations (KAN-389).
 *
 * <p>A printer without stations prints the whole order. A printer with stations prints what they
 * make, and nothing of an order they make nothing of. Every dish is on some ticket: while no
 * printer prints whole orders, each prints the dishes that would be on none too, under a heading
 * that names their station, or says that they have none. What staff took off an order they changed
 * goes the same way as its dishes, so whoever may be making it reads that it is off.
 *
 * @param tickets what each printer prints
 */
record StationTickets(List<Ticket> tickets) {

  /** Copies the tickets. */
  StationTickets {
    tickets = List.copyOf(tickets);
  }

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
    Set<UUID> printed =
        stations.byPrinter().values().stream().flatMap(List::stream).collect(Collectors.toSet());
    Predicate<OrderView.Line> isStray =
        line ->
            !wholeSomewhere && line.station().filter(one -> printed.contains(one.id())).isEmpty();
    List<Stray> strays = strays(order.lines().stream().filter(isStray).toList(), stations);
    List<Ticket> tickets = new ArrayList<>();
    for (Printer printer : kitchen) {
      List<UUID> its = stations.of(printer.getId());
      if (its.isEmpty()) {
        tickets.add(new Ticket(printer, Optional.empty()));
        continue;
      }
      Predicate<OrderView.Line> isItsOwn =
          line -> line.station().filter(one -> its.contains(one.id())).isPresent();
      List<OrderView.Line> made = order.lines().stream().filter(isItsOwn).toList();
      List<OrderView.Line> removed = removed(order, isItsOwn.or(isStray));
      if (!made.isEmpty() || !strays.isEmpty() || !removed.isEmpty()) {
        tickets.add(
            new Ticket(
                printer,
                Optional.of(
                    new StationPart(
                        names(Stream.concat(made.stream(), removed.stream().filter(isItsOwn))),
                        items(made),
                        strays,
                        items(removed)))));
      }
    }
    return new StationTickets(tickets);
  }

  /**
   * One station's part, to print it again: on that station's printers. When it has none, on those
   * that print whole orders, or else on every other station's, as for a new order. Nothing prints
   * when staff took its dishes off since the reprint was asked for: the change printed a ticket.
   *
   * @param order the order
   * @param stationId the station
   * @param kitchen the printers that print kitchen tickets
   * @param stations which stations each of them prints for
   * @return the tickets
   */
  static StationTickets ofStation(
      OrderView order, UUID stationId, List<Printer> kitchen, StationPrinters stations) {
    Predicate<OrderView.Line> isItsOwn =
        line -> line.station().filter(one -> one.id().equals(stationId)).isPresent();
    List<OrderView.Line> made = order.lines().stream().filter(isItsOwn).toList();
    if (made.isEmpty()) {
      return new StationTickets(List.of());
    }
    List<Printer> its =
        printers(kitchen, printer -> stations.of(printer.getId()).contains(stationId));
    if (its.isEmpty()) {
      its = printers(kitchen, printer -> stations.of(printer.getId()).isEmpty());
    }
    List<PrintableItem> removed = items(removed(order, isItsOwn));
    StationPart part = new StationPart(names(made.stream()), items(made), List.of(), removed);
    if (its.isEmpty()) {
      its = kitchen;
      part = new StationPart("", List.of(), strays(made, stations), removed);
    }
    Optional<StationPart> printed = Optional.of(part);
    return new StationTickets(its.stream().map(printer -> new Ticket(printer, printed)).toList());
  }

  /**
   * The stations without a printer whose dishes are on other stations' tickets.
   *
   * @return their names, or none
   */
  Set<String> stationsWithoutPrinter() {
    return tickets.stream()
        .flatMap(ticket -> ticket.part().stream())
        .flatMap(part -> part.strays().stream())
        .flatMap(stray -> stray.stationName().stream())
        .collect(Collectors.toSet());
  }

  private static List<Printer> printers(List<Printer> kitchen, Predicate<Printer> chosen) {
    return kitchen.stream().filter(chosen).toList();
  }

  /** What staff's last change took off the order, of the lines that a ticket is about. */
  private static List<OrderView.Line> removed(
      OrderView order, Predicate<OrderView.Line> isOnTicket) {
    return order.lastChange().map(OrderView.LastChange::removed).orElse(List.of()).stream()
        .filter(isOnTicket)
        .toList();
  }

  private static String names(Stream<OrderView.Line> made) {
    return made.flatMap(line -> line.station().stream())
        .map(Station::name)
        .distinct()
        .collect(Collectors.joining(", "));
  }

  /** By station, those without one last. A station the kitchen no longer has counts as none. */
  private static List<Stray> strays(List<OrderView.Line> lines, StationPrinters stations) {
    Map<Optional<Station>, List<OrderView.Line>> byStation = new LinkedHashMap<>();
    for (OrderView.Line line : lines) {
      Optional<Station> station =
          line.station().filter(one -> stations.stations().contains(one.id()));
      byStation.computeIfAbsent(station, key -> new ArrayList<>()).add(line);
    }
    return byStation.entrySet().stream()
        .sorted(Comparator.comparing(entry -> entry.getKey().isEmpty()))
        .map(entry -> new Stray(entry.getKey().map(Station::name), items(entry.getValue())))
        .toList();
  }

  private static List<PrintableItem> items(List<OrderView.Line> lines) {
    return lines.stream().map(OrderDocuments::item).toList();
  }
}

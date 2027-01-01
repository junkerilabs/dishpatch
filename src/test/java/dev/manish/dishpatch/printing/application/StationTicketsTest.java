package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.menu.KitchenRouting.Station;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.printing.domain.PrintableItem;
import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrinterRole;
import dev.manish.dishpatch.printing.domain.StationPart;
import dev.manish.dishpatch.printing.domain.StationPrinters;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.test.util.ReflectionTestUtils;

/** Which printer prints what of an order, by station (KAN-389). */
class StationTicketsTest {

  private static final Station GRILL = new Station(UUID.randomUUID(), "Grill");
  private static final Station FRYER = new Station(UUID.randomUUID(), "Fryer");
  private static final Station SOUPS = new Station(UUID.randomUUID(), "Soups");
  private static final Set<UUID> KITCHEN = Set.of(GRILL.id(), FRYER.id());

  private final Printer first = printer("First");
  private final Printer second = printer("Second");
  private final OrderView order =
      orderOf(line("Burger", GRILL), line("Fries", FRYER), line("Cola", null));

  @Test
  void noPrinterHasStations_eachPrintsTheWholeOrder() {
    StationTickets divided =
        StationTickets.ofOrder(
            order, List.of(first, second), new StationPrinters(KITCHEN, Map.of()));

    assertThat(divided.tickets())
        .extracting(StationTickets.Ticket::printer, StationTickets.Ticket::part)
        .containsExactly(tuple(first, Optional.empty()), tuple(second, Optional.empty()));
    assertThat(divided.stationsWithoutPrinter()).isEmpty();
  }

  /** The cola is on expo's whole ticket, so the grill's doesn't repeat it. */
  @Test
  void onePrinterForStation_andOneForWholeOrders() {
    StationTickets divided = divide(order, Map.of(first, List.of(GRILL)));

    assertThat(part(divided, first).stationNames()).isEqualTo("Grill");
    assertThat(names(part(divided, first).items())).containsExactly("Burger");
    assertThat(strays(divided, first)).isEmpty();
    assertThat(divided.tickets().get(1).part()).isEmpty();
    // The fryer has no printer, but expo's ticket has its dish.
    assertThat(divided.stationsWithoutPrinter()).isEmpty();
  }

  @Test
  void onePrinterForTwoStations_printsBothPartsOnOneTicket() {
    StationTickets divided = divide(order, Map.of(first, List.of(GRILL, FRYER)));

    assertThat(part(divided, first).stationNames()).isEqualTo("Grill, Fryer");
    assertThat(names(part(divided, first).items())).containsExactly("Burger", "Fries");
  }

  @Test
  void noPrinterForWholeOrders_dishWithoutStationIsOnEveryTicket() {
    StationTickets divided = divide(order, Map.of(first, List.of(GRILL), second, List.of(FRYER)));

    assertThat(names(part(divided, first).items())).containsExactly("Burger");
    assertThat(strays(divided, first)).containsExactly("none: Cola");
    assertThat(names(part(divided, second).items())).containsExactly("Fries");
    assertThat(strays(divided, second)).containsExactly("none: Cola");
  }

  @Test
  void printerWhoseStationsMakeNothing_printsNothing() {
    StationTickets divided =
        divide(
            orderOf(line("Burger", GRILL)), Map.of(first, List.of(GRILL), second, List.of(FRYER)));

    assertThat(divided.tickets()).extracting(StationTickets.Ticket::printer).containsExactly(first);
    assertThat(divided.stationsWithoutPrinter()).isEmpty();
  }

  /** The order was placed before the restaurant removed the bar, so it still names it. */
  @Test
  void dishOfRemovedStation_countsAsWithoutStation() {
    Station bar = new Station(UUID.randomUUID(), "Bar");

    StationTickets divided =
        divide(
            orderOf(line("Burger", GRILL), line("Mojito", bar)),
            Map.of(first, List.of(GRILL), second, List.of(FRYER)));

    assertThat(strays(divided, first)).containsExactly("none: Mojito");
    assertThat(part(divided, second).stationNames()).isEmpty();
    assertThat(strays(divided, second)).containsExactly("none: Mojito");
    assertThat(divided.stationsWithoutPrinter()).isEmpty();
  }

  /** Every kitchen printer has a station, and none has the fryer: its dishes must not be lost. */
  @Test
  void dishOfStationWithoutPrinter_isOnTheOtherTickets_underItsStation() {
    Station bar = new Station(UUID.randomUUID(), "Bar");
    StationPrinters assigned =
        new StationPrinters(
            Set.of(GRILL.id(), FRYER.id(), bar.id()),
            Map.of(first.getId(), List.of(GRILL.id()), second.getId(), List.of(bar.id())));

    StationTickets divided = StationTickets.ofOrder(order, List.of(first, second), assigned);

    assertThat(names(part(divided, first).items())).containsExactly("Burger");
    assertThat(strays(divided, first)).containsExactly("Fryer: Fries", "none: Cola");
    assertThat(part(divided, first).allStationNames()).isEqualTo("Grill, Fryer");
    assertThat(part(divided, second).items()).isEmpty();
    assertThat(strays(divided, second)).containsExactly("Fryer: Fries", "none: Cola");
    assertThat(divided.stationsWithoutPrinter()).containsExactly("Fryer");
  }

  /** The fryer may be making the fries already, so its printer has to say that they are off. */
  @Test
  void dishTakenOff_isOnItsStationsTicket_alsoWhenNothingElseIs() {
    OrderView changed =
        without(
            new OrderView.Line[] {line("Fries", FRYER), line("Party platter", null)},
            line("Burger", GRILL));

    StationTickets divided = divide(changed, Map.of(first, List.of(GRILL), second, List.of(FRYER)));

    assertThat(names(part(divided, first).items())).containsExactly("Burger");
    assertThat(names(part(divided, first).removed())).containsExactly("Party platter");
    assertThat(part(divided, second).stationNames()).isEqualTo("Fryer");
    assertThat(part(divided, second).items()).isEmpty();
    assertThat(names(part(divided, second).removed())).containsExactly("Fries", "Party platter");
  }

  @Test
  void dishTakenOff_thatIsOnTheWholeTicket_isNotRepeatedAtOtherStations() {
    OrderView changed = without(new OrderView.Line[] {line("Fries", FRYER)}, line("Burger", GRILL));

    StationTickets divided = divide(changed, Map.of(first, List.of(GRILL)));

    assertThat(part(divided, first).removed()).isEmpty();
    assertThat(divided.tickets().get(1).part()).isEmpty();
  }

  /** Every way to give three stations to two printers, whatever makes the dish. */
  @ParameterizedTest
  @MethodSource("assignments")
  void everyDishOfAnOrder_andEveryOneTakenOff_isOnSomeTicket(
      List<Station> ofFirst, List<Station> ofSecond) {
    Station bar = new Station(UUID.randomUUID(), "Bar");
    OrderView everything =
        without(
            new OrderView.Line[] {
              line("No steak", GRILL),
              line("No rings", FRYER),
              line("No broth", SOUPS),
              line("No daiquiri", bar),
              line("No platter", null)
            },
            line("Burger", GRILL),
            line("Fries", FRYER),
            line("Soup", SOUPS),
            line("Mojito", bar),
            line("Cola", null));
    Map<UUID, List<UUID>> byPrinter = new HashMap<>();
    if (!ofFirst.isEmpty()) {
      byPrinter.put(first.getId(), ofFirst.stream().map(Station::id).toList());
    }
    if (!ofSecond.isEmpty()) {
      byPrinter.put(second.getId(), ofSecond.stream().map(Station::id).toList());
    }

    StationTickets divided =
        StationTickets.ofOrder(
            everything,
            List.of(first, second),
            new StationPrinters(Set.of(GRILL.id(), FRYER.id(), SOUPS.id()), byPrinter));

    Set<String> printed = new HashSet<>();
    Set<String> takenOff = new HashSet<>();
    for (StationTickets.Ticket ticket : divided.tickets()) {
      if (ticket.part().isEmpty()) {
        everything.lines().forEach(line -> printed.add(line.itemName()));
        everything
            .lastChange()
            .ifPresent(change -> change.removed().forEach(line -> takenOff.add(line.itemName())));
        continue;
      }
      StationPart part = ticket.part().get();
      printed.addAll(names(part.items()));
      part.strays().forEach(stray -> printed.addAll(names(stray.items())));
      takenOff.addAll(names(part.removed()));
    }
    assertThat(printed).containsExactlyInAnyOrder("Burger", "Fries", "Soup", "Mojito", "Cola");
    assertThat(takenOff)
        .containsExactlyInAnyOrder("No steak", "No rings", "No broth", "No daiquiri", "No platter");
  }

  static Stream<Arguments> assignments() {
    List<List<Station>> subsets =
        List.of(
            List.of(),
            List.of(GRILL),
            List.of(FRYER),
            List.of(SOUPS),
            List.of(GRILL, FRYER),
            List.of(GRILL, SOUPS),
            List.of(FRYER, SOUPS),
            List.of(GRILL, FRYER, SOUPS));
    return subsets.stream().flatMap(one -> subsets.stream().map(other -> Arguments.of(one, other)));
  }

  @Test
  void oneStationAgain_onItsPrinters() {
    StationTickets again =
        StationTickets.ofStation(
            order,
            GRILL.id(),
            List.of(first, second),
            stations(Map.of(first, List.of(GRILL, FRYER))));

    assertThat(again.tickets()).extracting(StationTickets.Ticket::printer).containsExactly(first);
    assertThat(part(again, first).stationNames()).isEqualTo("Grill");
    assertThat(names(part(again, first).items())).containsExactly("Burger");
    assertThat(strays(again, first)).isEmpty();
  }

  @Test
  void oneStationAgain_withoutItsOwnPrinter_onTheOneForWholeOrders() {
    StationTickets again =
        StationTickets.ofStation(
            order, FRYER.id(), List.of(first, second), stations(Map.of(first, List.of(GRILL))));

    assertThat(again.tickets()).extracting(StationTickets.Ticket::printer).containsExactly(second);
    assertThat(names(part(again, second).items())).containsExactly("Fries");
  }

  @Test
  void oneStationAgain_withNoPrinterForIt_onTheOtherStations() {
    StationTickets again =
        StationTickets.ofStation(
            order, FRYER.id(), List.of(first), stations(Map.of(first, List.of(GRILL))));

    assertThat(part(again, first).items()).isEmpty();
    assertThat(strays(again, first)).containsExactly("Fryer: Fries");
    assertThat(part(again, first).allStationNames()).isEqualTo("Fryer");
    assertThat(again.stationsWithoutPrinter()).containsExactly("Fryer");
  }

  /** Staff took the station's dishes off after the reprint was asked for. */
  @Test
  void oneStationAgain_thatMakesNothingOfTheOrderAnyMore_printsNoEmptyTicket() {
    UUID gone = UUID.randomUUID();

    assertThat(
            StationTickets.ofStation(
                    order, gone, List.of(first), stations(Map.of(first, List.of(GRILL))))
                .tickets())
        .isEmpty();
    assertThat(StationTickets.ofStation(order, gone, List.of(first), stations(Map.of())).tickets())
        .isEmpty();
  }

  private StationTickets divide(OrderView divided, Map<Printer, List<Station>> assigned) {
    return StationTickets.ofOrder(divided, List.of(first, second), stations(assigned));
  }

  private static StationPrinters stations(Map<Printer, List<Station>> assigned) {
    return new StationPrinters(
        KITCHEN,
        assigned.entrySet().stream()
            .collect(
                Collectors.toMap(
                    entry -> entry.getKey().getId(),
                    entry -> entry.getValue().stream().map(Station::id).toList())));
  }

  private static StationPart part(StationTickets divided, Printer on) {
    return divided.tickets().stream()
        .filter(ticket -> ticket.printer().equals(on))
        .findFirst()
        .orElseThrow()
        .part()
        .orElseThrow();
  }

  /** The dishes that no printer has as its own, each after its station's name or "none". */
  private static List<String> strays(StationTickets divided, Printer on) {
    return part(divided, on).strays().stream()
        .flatMap(stray ->
            names(stray.items()).stream()
                .map(name -> "%s: %s".formatted(stray.stationName().orElse("none"), name)))
        .toList();
  }

  private static List<String> names(List<PrintableItem> items) {
    return items.stream().map(PrintableItem::name).toList();
  }

  private static Printer printer(String name) {
    Printer added = new Printer(UUID.randomUUID(), name, name, PrinterRole.KITCHEN);
    ReflectionTestUtils.setField(added, "id", UUID.randomUUID());
    return added;
  }

  private static OrderView orderOf(OrderView.Line... lines) {
    OrderView view = mock(OrderView.class);
    given(view.lines()).willReturn(List.of(lines));
    return view;
  }

  /** The order after staff took these lines off. */
  private static OrderView without(OrderView.Line[] removed, OrderView.Line... lines) {
    OrderView view = orderOf(lines);
    given(view.lastChange())
        .willReturn(Optional.of(new OrderView.LastChange(Instant.EPOCH, List.of(removed))));
    return view;
  }

  private static OrderView.Line line(String item, Station station) {
    return new OrderView.Line(
        UUID.randomUUID(),
        UUID.randomUUID(),
        item,
        1,
        0,
        BigDecimal.TEN,
        BigDecimal.TEN,
        List.of(),
        "",
        Optional.ofNullable(station),
        Optional.empty(),
        Optional.empty());
  }
}

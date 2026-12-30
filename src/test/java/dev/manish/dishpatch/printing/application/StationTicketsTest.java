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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/** Which printer prints what of an order, by station (KAN-389). */
class StationTicketsTest {

  private static final Station GRILL = new Station(UUID.randomUUID(), "Grill");
  private static final Station FRYER = new Station(UUID.randomUUID(), "Fryer");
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
    assertThat(divided.withoutPrinter()).isEmpty();
  }

  /** The cola is on expo's whole ticket, so the grill's doesn't repeat it. */
  @Test
  void onePrinterForStation_andOneForWholeOrders() {
    StationTickets divided = divide(order, Map.of(first, List.of(GRILL)));

    assertThat(part(divided, first).stationNames()).isEqualTo("Grill");
    assertThat(names(part(divided, first).items())).containsExactly("Burger");
    assertThat(part(divided, first).unassigned()).isEmpty();
    assertThat(divided.tickets().get(1).part()).isEmpty();
    // The fryer has no printer, but expo's ticket has its dish.
    assertThat(divided.withoutPrinter()).isEmpty();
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
    assertThat(names(part(divided, first).unassigned())).containsExactly("Cola");
    assertThat(names(part(divided, second).items())).containsExactly("Fries");
    assertThat(names(part(divided, second).unassigned())).containsExactly("Cola");
  }

  @Test
  void printerWhoseStationsMakeNothing_printsNothing() {
    StationTickets divided =
        divide(
            orderOf(line("Burger", GRILL)), Map.of(first, List.of(GRILL), second, List.of(FRYER)));

    assertThat(divided.tickets()).extracting(StationTickets.Ticket::printer).containsExactly(first);
    assertThat(divided.withoutPrinter()).isEmpty();
  }

  /** The order was placed before the restaurant removed the bar, so it still names it. */
  @Test
  void dishOfRemovedStation_countsAsWithoutStation() {
    Station bar = new Station(UUID.randomUUID(), "Bar");

    StationTickets divided =
        divide(
            orderOf(line("Burger", GRILL), line("Mojito", bar)),
            Map.of(first, List.of(GRILL), second, List.of(FRYER)));

    assertThat(names(part(divided, first).unassigned())).containsExactly("Mojito");
    assertThat(part(divided, second).stationNames()).isEmpty();
    assertThat(names(part(divided, second).unassigned())).containsExactly("Mojito");
    assertThat(divided.withoutPrinter()).isEmpty();
  }

  @Test
  void stationThatNoPrinterPrints_isNamed() {
    StationTickets divided =
        StationTickets.ofOrder(order, List.of(first), stations(Map.of(first, List.of(GRILL))));

    assertThat(names(part(divided, first).unassigned())).containsExactly("Cola");
    assertThat(divided.withoutPrinter()).contains("Fryer");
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
    assertThat(part(again, first).unassigned()).isEmpty();
  }

  @Test
  void oneStationAgain_withoutItsOwnPrinter_onTheOneForWholeOrders() {
    StationTickets again =
        StationTickets.ofStation(
            order, FRYER.id(), List.of(first, second), stations(Map.of(first, List.of(GRILL))));

    assertThat(again.tickets()).extracting(StationTickets.Ticket::printer).containsExactly(second);
    assertThat(names(part(again, second).items())).containsExactly("Fries");
  }

  /** The station's printer was removed after the reprint was asked for. */
  @Test
  void oneStationAgain_withNoPrinterLeft_isNamed() {
    StationTickets again =
        StationTickets.ofStation(
            order, FRYER.id(), List.of(first), stations(Map.of(first, List.of(GRILL))));

    assertThat(again.tickets()).isEmpty();
    assertThat(again.withoutPrinter()).contains("Fryer");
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
        Optional.ofNullable(station));
  }
}

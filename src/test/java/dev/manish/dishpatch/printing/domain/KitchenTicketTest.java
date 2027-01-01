package dev.manish.dishpatch.printing.domain;

import static dev.manish.dishpatch.printing.domain.PrintableOrders.STORE;
import static dev.manish.dishpatch.printing.domain.PrintableOrders.delivery;
import static dev.manish.dishpatch.printing.domain.PrintableOrders.with;
import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.printing.domain.PrintableOrder.Customer;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class KitchenTicketTest {

  private static List<ReceiptLine> print(PrintableOrder order) {
    return KitchenTicket.lines(
        order, STORE, new ReceiptWriter(ReceiptCharset.ASCII, PrinterProfile.HSPOS_HS_C830ULWB));
  }

  @ParameterizedTest
  @CsvSource({
    "delivery, kitchen-delivery.txt",
    "longOrder, kitchen-long.txt",
    "pickup, kitchen-pickup.txt"
  })
  void lines_eachKindOfOrder_matchesGoldenPrint(String order, String golden) {
    PrintableOrder sample =
        switch (order) {
          case "delivery" -> delivery();
          case "pickup" -> PrintableOrders.pickup();
          default -> PrintableOrders.longOrder();
        };

    GoldenPrints.assertMatches(print(sample), golden);
  }

  /** KAN-486: the first courses of a table, and what waits. */
  @Test
  void lines_tableWithMoreToCome_matchesGoldenPrint() {
    GoldenPrints.assertMatches(print(PrintableOrders.table()), "kitchen-table.txt");
  }

  /** KAN-486: the ticket of a course that staff just sent. */
  @Test
  void lines_sentCourse_matchesGoldenPrint() {
    GoldenPrints.assertMatches(
        print(PrintableOrders.table().withToCome("").ofCourse("Mains")), "kitchen-course.txt");
  }

  /** KAN-389: a station's part, and the dishes that would be on no ticket. */
  @Test
  void lines_partOfAnOrder_matchesGoldenPrint() {
    List<PrintableItem> items = delivery().items();
    StationPart part =
        new StationPart(
            "Fryer, Grill",
            items.subList(0, 1),
            List.of(
                new StationPart.Stray(Optional.of("Soups"), items.subList(1, 2)),
                new StationPart.Stray(Optional.empty(), items.subList(0, 1))),
            List.of());

    GoldenPrints.assertMatches(printPart(delivery(), part), "kitchen-station.txt");
  }

  /** A dish that staff added, one with another quantity and one they took off. */
  @Test
  void lines_partOfChangedOrder_matchesGoldenPrint() {
    StationPart part =
        new StationPart(
            "Fryer",
            List.of(changed("Fried calamari", "ADDED"), changed("Spring roll", "WAS 2x")),
            List.of(
                new StationPart.Stray(
                    Optional.empty(), List.of(changed("Party platter", "ADDED")))),
            List.of(changed("Onion rings", "REMOVED")));

    GoldenPrints.assertMatches(printPart(changedOrder(), part), "kitchen-station-changed.txt");
  }

  /** The change was at another station, so this one must not take its ticket for new work. */
  @Test
  void lines_changedOrder_saysWhenThisStationsDishesAreTheSame() {
    StationPart same =
        new StationPart("Fryer", List.of(changed("Fries", "")), List.of(), List.of());
    StationPart another =
        new StationPart("Fryer", List.of(changed("Fries", "NEW NOTE")), List.of(), List.of());

    assertThat(printPart(changedOrder(), same))
        .extracting(ReceiptLine::text)
        .containsSubsequence("ORDER CHANGED 9:40 PM", "SAME DISHES AS BEFORE", "1x FRIES");
    assertThat(printPart(changedOrder(), another))
        .extracting(ReceiptLine::text)
        .doesNotContain("SAME DISHES AS BEFORE");
    assertThat(printPart(delivery(), same))
        .extracting(ReceiptLine::text)
        .doesNotContain("SAME DISHES AS BEFORE");
  }

  private static PrintableOrder changedOrder() {
    PrintableOrder order = delivery();
    return with(
        order,
        b -> b.change(new PrintableOrder.Change(order.placedAt().plusSeconds(780), List.of())));
  }

  private static PrintableItem changed(String name, String change) {
    return new PrintableItem(name, 1, BigDecimal.TEN, List.of(), "", change);
  }

  private static List<ReceiptLine> printPart(PrintableOrder order, StationPart part) {
    return KitchenTicket.lines(
        order,
        STORE,
        part,
        new ReceiptWriter(ReceiptCharset.ASCII, PrinterProfile.HSPOS_HS_C830ULWB));
  }

  @Test
  void lines_neverPrintPrices() {
    assertThat(print(PrintableOrders.longOrder()))
        .extracting(ReceiptLine::text)
        .noneMatch(line -> line.contains("$"));
  }

  @Test
  void lines_dueTimeAndOrderNote_comeBeforeTheItemsInLargePrint() {
    List<ReceiptLine> lines = print(delivery());

    assertThat(lines)
        .extracting(ReceiptLine::text)
        .containsSubsequence("DELIVER BY 9:57 PM", "RING THE SIDE DOOR", "1x FRIED CALAMARI");
    assertThat(lines)
        .filteredOn(line -> line.text().equals("DELIVER BY 9:57 PM"))
        .singleElement()
        .satisfies(line -> assertThat(line.style().tall()).isTrue());
  }

  @Test
  void lines_foldsAccentsLikeTheReceipt() {
    PrintableOrder order = with(delivery(), b -> b.customer(new Customer("Zoë Brontë", "")));

    assertThat(print(order)).extracting(ReceiptLine::text).contains("For: Zoe Bronte");
  }

  @Test
  void lines_anonymousOrderWithoutNote_skipsThoseLines() {
    PrintableOrder order =
        with(PrintableOrders.pickup(), b -> b.customer(new Customer("", "")).due(DueTime.UNKNOWN));

    assertThat(print(order))
        .extracting(ReceiptLine::text)
        .noneMatch(line ->
            line.startsWith("For:") || line.startsWith("ORDER NOTE") || line.contains("READY"));
  }

  @Test
  void lines_orderToEatIn_saysSoWithItsLabel() {
    assertThat(print(with(PrintableOrders.pickup(), b -> b.forHere("Table 12"))))
        .extracting(ReceiptLine::text)
        .contains("#1042  FOR HERE - TABLE 12");
    assertThat(print(with(PrintableOrders.pickup(), b -> b.forHere(""))))
        .extracting(ReceiptLine::text)
        .contains("#1042  FOR HERE");
  }

  @Test
  void lines_cateringOrder_saysSoOnTop() {
    assertThat(print(with(delivery(), b -> b.catering())).getFirst().text())
        .contains("*** CATERING ***");
    assertThat(print(delivery()).getFirst().text()).contains("*** KITCHEN ***");
  }
}

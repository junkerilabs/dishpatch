package dev.manish.dishpatch.printing.domain;

import static dev.manish.dishpatch.printing.domain.PrintableOrders.STORE;
import static dev.manish.dishpatch.printing.domain.PrintableOrders.delivery;
import static dev.manish.dishpatch.printing.domain.PrintableOrders.with;
import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.printing.domain.PrintableOrder.Customer;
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
                new StationPart.Stray(Optional.empty(), items.subList(0, 1))));

    GoldenPrints.assertMatches(
        KitchenTicket.lines(
            delivery(),
            STORE,
            part,
            new ReceiptWriter(ReceiptCharset.ASCII, PrinterProfile.HSPOS_HS_C830ULWB)),
        "kitchen-station.txt");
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

package dev.manish.dishpatch.printing.domain;

import static dev.manish.dishpatch.printing.domain.PrintableOrders.STORE;
import static dev.manish.dishpatch.printing.domain.PrintableOrders.delivery;
import static dev.manish.dishpatch.printing.domain.PrintableOrders.pickup;
import static dev.manish.dishpatch.printing.domain.PrintableOrders.with;
import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.printing.domain.PrintableOrder.Customer;
import dev.manish.dishpatch.printing.domain.PrintableOrder.Delivery;
import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The receipt's parts and options, plus golden prints for each kind of order. */
class CustomerReceiptTest {

  private static final PrinterProfile PROFILE = PrinterProfile.HSPOS_HS_C830ULWB.forReceipts();

  private static List<ReceiptLine> print(PrintableOrder order, ReceiptOptions options) {
    return CustomerReceipt.lines(
        order, STORE, options, new ReceiptWriter(ReceiptCharset.ASCII, PROFILE));
  }

  private static List<String> text(PrintableOrder order, ReceiptOptions options) {
    return print(order, options).stream().map(line -> line.text() + line.value()).toList();
  }

  private static List<String> text(PrintableOrder order) {
    return text(order, ReceiptOptions.DEFAULT);
  }

  @ParameterizedTest
  @CsvSource({
    "delivery, receipt-delivery.txt",
    "pickup, receipt-pickup.txt",
    "refunded, receipt-refunded.txt",
    "longOrder, receipt-long.txt",
    "driverNoteOnly, receipt-delivery-driver-note.txt"
  })
  void lines_eachKindOfOrder_matchesGoldenPrint(String order, String golden) {
    PrintableOrder sample =
        switch (order) {
          case "delivery" -> delivery();
          case "pickup" -> pickup();
          case "refunded" -> PrintableOrders.refunded();
          case "driverNoteOnly" -> driverNoteOnly();
          default -> PrintableOrders.longOrder();
        };

    GoldenPrints.assertMatches(print(sample, ReceiptOptions.DEFAULT), golden);
  }

  /** What a real delivery order prints: the customer's note for the driver, no drop-off choice. */
  private static PrintableOrder driverNoteOnly() {
    return with(
        delivery(),
        b ->
            b.delivery(
                new Delivery(
                    List.of("123 Oak Ave", "Allentown, PA 18101"),
                    Dropoff.UNSPECIFIED,
                    "Gate code 1234, then the second door on the left past the bikes")));
  }

  /** KAN-485: what guests share comes first, then each guest's dishes. */
  @Test
  void lines_tableWithSeats_matchesGoldenPrint() {
    GoldenPrints.assertMatches(
        print(PrintableOrders.table(), ReceiptOptions.DEFAULT), "receipt-table.txt");
  }

  /** A signed-in customer's order has a name and no phone number of its own. */
  @Test
  void lines_signedInCustomer_matchesGoldenPrint() {
    PrintableOrder order = with(delivery(), b -> b.customer(new Customer("James Doe", "")));

    GoldenPrints.assertMatches(
        print(order, ReceiptOptions.DEFAULT), "receipt-delivery-signed-in.txt");
  }

  @Test
  void lines_fullCustomerName_matchesGoldenPrint() {
    ReceiptOptions options = new ReceiptOptions("", "", true, false, Set.of());

    GoldenPrints.assertMatches(print(delivery(), options), "receipt-delivery-full-name.txt");
  }

  /**
   * KAN-290: the full name printed in the address block even where the location had it shortened.
   */
  @Test
  void lines_shortCustomerName_neverPrintsTheLastName() {
    PrintableOrder pickup =
        with(pickup(), b -> b.customer(new Customer("  James  Doe ", "+14847532984")));

    assertThat(text(delivery())).noneMatch(line -> line.toUpperCase(Locale.ROOT).contains("DOE"));
    assertThat(text(pickup))
        .contains("CUSTOMER NAME : JAMES D.", "PHONE         : (484) 753-2984")
        .noneMatch(line -> line.toUpperCase(Locale.ROOT).contains("DOE"));
  }

  @Test
  void lines_driverNote_hidesWithTheAddress() {
    ReceiptOptions options =
        new ReceiptOptions("", "", false, false, Set.of(ReceiptSection.DELIVERY_ADDRESS));

    assertThat(text(delivery(), options))
        .contains("DROP-OFF: LEAVE AT DOOR")
        .noneMatch(line -> line.contains("Gate code") || line.contains("(484) 753-2984 "))
        .doesNotContain("PHONE         : (484) 753-2984", "DELIVER TO:");
  }

  @Test
  void lines_windows1252_keepsAccentsInTheGoldenPrint() {
    List<ReceiptLine> lines =
        CustomerReceipt.lines(
            PrintableOrders.longOrder(),
            STORE,
            ReceiptOptions.DEFAULT,
            new ReceiptWriter(ReceiptCharset.WINDOWS_1252, PROFILE));

    GoldenPrints.assertMatches(lines, "receipt-long-windows-1252.txt");
  }

  @Test
  void lines_deliveryOrder_printsTheApprovedLayout() {
    assertThat(text(delivery()))
        .containsSubsequence(
            "M A K A L U   P I Z Z A",
            "123 Main St",
            "Allentown, PA 18101",
            "(484) 753-2984",
            " ONLINE        DELIVERY ",
            "ORDER #       : ORDER-00002",
            "CUSTOMER NAME : JAMES D.",
            "PHONE         : (484) 753-2984",
            "DELIVERY TIME : Oct 13 9:57 PM",
            "ORDERED       : TUE, Oct 13, 9:27 PM",
            "PAYMENT       : Paid online",
            " PAID (DO NOT CHARGE) ",
            "DELIVER TO:",
            "123 Oak Ave",
            "Driver: Gate code 1234",
            "DROP-OFF: LEAVE AT DOOR",
            "CUSTOMER NOTES:",
            "Ring the side door",
            "MENU ITEMS" + " ".repeat(35) + "AMT",
            "1  Fried Calamari",
            " ".repeat(38) + "12.95",
            "2  Chicken Momo",
            "      Style: Steamed",
            "      Extras: Extra sauce (+0.50)",
            "      Note: no cilantro",
            "      2 x 9.00" + " ".repeat(24) + "18.00",
            "3 ITEMS              Subtotal       :      30.95",
            "TOTAL" + " ".repeat(14) + "32.81");
  }

  @Test
  void lines_everyKindOfOrder_fitsThePaper() {
    for (PrintableOrder order :
        List.of(delivery(), pickup(), PrintableOrders.refunded(), PrintableOrders.longOrder())) {
      assertThat(print(order, ReceiptOptions.DEFAULT))
          .allSatisfy(line -> {
            int text = line.text().length() * (line.style().wide() ? 2 : 1);
            assertThat(text + 2 * line.value().length()).isLessThanOrEqualTo(48);
          });
    }
  }

  @Test
  void lines_paidOrder_printsTheStampWhiteOnBlack() {
    assertThat(print(delivery(), ReceiptOptions.DEFAULT))
        .contains(
            new ReceiptLine(
                " PAID (DO NOT CHARGE) ",
                LineStyle.NORMAL.aligned(Alignment.CENTER).withBold().withTall().withInverted()));
  }

  @Test
  void lines_cashPickup_asksToCollectTheTotal() {
    assertThat(text(pickup()))
        .contains("NOT PAID - COLLECT $22.68", "CUSTOMER NAME : ALEX", "PICKUP TIME   : ~20 MIN")
        .noneMatch(line -> line.contains("DELIVER TO"));
  }

  /** A long name of the restaurant's own way to pay is cut, so the amounts stay in one column. */
  @Test
  void lines_severalPayments_areListedUnderTheTotal_withWhatIsLeft() {
    PrintableOrder.Payments parts =
        new PrintableOrder.Payments(
            List.of(
                new PrintableOrder.Paid("Cash", new BigDecimal("10.00")),
                new PrintableOrder.Paid(
                    "Gift card C6WN",
                    new BigDecimal("2.00"),
                    Optional.of(new BigDecimal("3.50")),
                    ""),
                new PrintableOrder.Paid("House account of staff", new BigDecimal("0.68"))),
            new BigDecimal("10.00"));

    List<String> lines = text(with(pickup(), b -> b.payments(parts)));

    assertThat(lines).contains("PART PAID - COLLECT $10.00");
    assertThat(lines.stream().map(line -> line.strip().replaceAll(" +", " ")))
        .containsSubsequence(
            "TOTAL 22.68",
            "Cash : 10.00",
            "Gift card C6WN : 2.00",
            "Left on card : 3.50",
            "House account : 0.68",
            "Left to pay : 10.00");
    assertThat(lines).allMatch(line -> line.length() <= 48);
  }

  /** The card networks want the application on the chip and its id on a guest's receipt. */
  @Test
  void lines_cardOnReader_nameTheCardWithItsChip() {
    PrintableOrder.Payments card =
        new PrintableOrder.Payments(
            List.of(
                new PrintableOrder.Paid(
                    "Visa 4242",
                    new BigDecimal("22.68"),
                    Optional.empty(),
                    "Visa Credit, AID A0000000031010")),
            BigDecimal.ZERO);

    assertThat(
            text(with(pickup(), b -> b.payments(card))).stream()
                .map(line -> line.strip().replaceAll(" +", " ")))
        .containsSubsequence("TOTAL 22.68", "Visa 4242 : 22.68", "Visa Credit, AID A0000000031010");
  }

  @Test
  void lines_pendingPayment_asksStaffToCheck() {
    assertThat(text(with(pickup(), b -> b.payment(PaymentState.PENDING))))
        .contains("PAYMENT PENDING - CHECK BEFORE HANDOFF");
  }

  @Test
  void lines_unknownDueTime_printsNoDueLine() {
    assertThat(text(with(delivery(), b -> b.due(DueTime.UNKNOWN))))
        .noneMatch(line -> line.contains(" TIME "));
  }

  @Test
  void lines_orderForHere_printsTheTable() {
    assertThat(text(with(pickup(), b -> b.forHere("Table 12"))))
        .contains("TABLE / NAME  : TABLE 12", "READY BY      : ~20 MIN")
        .anyMatch(line -> line.startsWith(" ONLINE") && line.endsWith("FOR HERE "));
  }

  @Test
  void lines_tillOrder_namesOnlyTheKindOfOrder() {
    assertThat(text(PrintableOrders.longOrder()))
        .contains(" ".repeat(9) + "PICKUP" + " ".repeat(9))
        .noneMatch(line -> line.contains("TILL"));
  }

  @Test
  void lines_cateringFromTheWebsite_dropsToSizeThatFits() {
    assertThat(print(with(delivery(), b -> b.catering()), ReceiptOptions.DEFAULT))
        .contains(
            new ReceiptLine(
                " ONLINE" + " ".repeat(23) + "CATERING DELIVERY ",
                LineStyle.NORMAL.withBold().withTall().withInverted()));
  }

  @Test
  void lines_handToCustomer_printsTheDropOff() {
    PrintableOrder order =
        with(delivery(), b -> b.delivery(new Delivery(List.of(), Dropoff.HAND_TO_CUSTOMER, "")));

    assertThat(text(order)).contains("DROP-OFF: HAND TO CUSTOMER").doesNotContain("DELIVER TO:");
  }

  @Test
  void lines_deliveryWithoutDropOff_printsNoDropOffLine() {
    PrintableOrder order =
        with(
            delivery(),
            b -> b.delivery(new Delivery(List.of("1 Elm St"), Dropoff.UNSPECIFIED, "")));

    assertThat(text(order)).contains("1 Elm St").noneMatch(line -> line.contains("DROP-OFF"));
  }

  @Test
  void lines_anonymousOrder_printsNoCustomerLines() {
    PrintableOrder order = with(delivery(), b -> b.customer(new Customer("", "")));

    assertThat(text(order))
        .contains("DELIVER TO:")
        .noneMatch(line -> line.startsWith("CUSTOMER NAME") || line.startsWith("PHONE"));
  }

  @Test
  void lines_locationOptions_changeTheReceipt() {
    ReceiptOptions options =
        new ReceiptOptions(
            "Order online at makalupizza.com",
            "See you soon!",
            true,
            true,
            EnumSet.of(
                ReceiptSection.STORE_ADDRESS,
                ReceiptSection.ITEM_PRICES,
                ReceiptSection.DELIVERY_ADDRESS,
                ReceiptSection.PAYMENT_STAMP,
                ReceiptSection.TOTALS_BREAKDOWN,
                ReceiptSection.ITEM_NOTES));

    List<String> lines = text(delivery(), options);

    assertThat(lines)
        .contains("Order online at makalupizza.com", "CUSTOMER NAME : JAMES DOE", "3 ITEMS")
        .contains("MENU ITEMS", "TOTAL" + " ".repeat(14) + "32.81")
        .endsWith("See you soon!");
    assertThat(String.join("\n", lines))
        .doesNotContain("123 Main St", "DELIVER TO", "DO NOT CHARGE", "Subtotal", "no cilantro")
        .doesNotContain("9.00", "0.50", "AMT");
    assertThat(print(delivery(), options))
        .contains(
            new ReceiptLine(
                "1  Fried Calamari", LineStyle.NORMAL.withBold().withTall().withWide()));
  }

  @Test
  void lines_everyOptionalSectionHidden_keepsOrderEssentials() {
    List<String> lines =
        text(delivery(), new ReceiptOptions("", "", false, false, Set.of(ReceiptSection.values())));

    assertThat(lines)
        .contains("M A K A L U   P I Z Z A", "ORDER #       : ORDER-00002")
        .contains("CUSTOMER NAME : JAMES D.", "1  Fried Calamari")
        .noneMatch(line -> line.contains("(484)") || line.contains("9:27") || line.contains("NOTE"))
        .noneMatch(line -> line.contains(" TIME ") || line.contains("(+"));
  }

  @Test
  void lines_addOnPricesHidden_keepsTheItemAmount() {
    ReceiptOptions options =
        new ReceiptOptions("", "", false, false, Set.of(ReceiptSection.ADD_ON_PRICES));

    assertThat(text(delivery(), options))
        .contains("      Extras: Extra sauce", "      2 x 9.00" + " ".repeat(24) + "18.00");
  }

  @Test
  void lines_dishOfItsOwnPrice_printsTheFullPriceAndWhatCameOff() {
    PrintableItem momo =
        new PrintableItem(
            "Momo",
            2,
            new BigDecimal("9.00"),
            List.of(),
            "",
            "",
            "",
            Optional.empty(),
            new PrintableItem.Off("Free (1 of 2)", new BigDecimal("9.00")));

    assertThat(text(with(pickup(), b -> b.items(List.of(momo)))))
        .containsSubsequence(
            "      2 x 9.00" + " ".repeat(24) + "18.00",
            "      Free (1 of 2)" + " ".repeat(24) + "-9.00");
  }

  @Test
  void lines_longOrderNumber_goesUnderItsLabel() {
    assertThat(print(PrintableOrders.longOrder(), ReceiptOptions.DEFAULT))
        .containsSubsequence(
            new ReceiptLine("ORDER #:", LineStyle.NORMAL),
            new ReceiptLine("ONLINE-2026-1234567890", LineStyle.NORMAL.withBold().withWide()));
  }

  @Test
  void lines_longStoreName_printsWithoutTheSpaces() {
    PrintableStore store =
        new PrintableStore("The Himalayan Kitchen of Allentown", List.of(), "", "makalupizza.com");

    List<ReceiptLine> lines =
        CustomerReceipt.lines(
            pickup(),
            store,
            ReceiptOptions.DEFAULT,
            new ReceiptWriter(ReceiptCharset.ASCII, PROFILE));

    assertThat(lines)
        .extracting(ReceiptLine::text)
        .startsWith("THE HIMALAYAN KITCHEN OF ALLENTOWN", "makalupizza.com");
  }

  @Test
  void lines_feesThatAreZero_printNoLine() {
    assertThat(text(pickup()))
        .contains(" ".repeat(21) + "Tax            :       1.68")
        .noneMatch(line -> line.contains(" fee ") || line.contains("surcharge"));
  }

  @Test
  void lines_breakdownWithEveryFee_printsEachLineAndTheRefund() {
    assertThat(text(PrintableOrders.refunded()).stream().map(String::strip))
        .containsSubsequence(
            "Discount       :      -5.00",
            "Delivery fee   :       3.99",
            "Restaurant fee :       1.50",
            "Service fee    :       1.00",
            "Card surcharge :       0.35",
            "Tax            :       1.86",
            "Tip            :       4.00",
            "Refunded       :     -12.95");
  }

  @Test
  void dropoffText_unspecified_isEmpty() {
    assertThat(CustomerReceipt.dropoffText(Dropoff.UNSPECIFIED)).isEmpty();
  }

  @Test
  void itemCount_addsQuantities() {
    assertThat(delivery().itemCount()).isEqualTo(3);
  }
}

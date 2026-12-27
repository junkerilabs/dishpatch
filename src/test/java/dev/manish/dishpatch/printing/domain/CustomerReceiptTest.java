package dev.manish.dishpatch.printing.domain;

import static dev.manish.dishpatch.printing.domain.PrintableOrders.STORE;
import static dev.manish.dishpatch.printing.domain.PrintableOrders.delivery;
import static dev.manish.dishpatch.printing.domain.PrintableOrders.pickup;
import static dev.manish.dishpatch.printing.domain.PrintableOrders.usd;
import static dev.manish.dishpatch.printing.domain.PrintableOrders.with;
import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.printing.domain.PrintableItem.AddOn;
import dev.manish.dishpatch.printing.domain.PrintableOrder.Customer;
import dev.manish.dishpatch.printing.domain.PrintableOrder.Delivery;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The legacy "modern receipt" tests, plus golden prints for each kind of order. */
class CustomerReceiptTest {

  private static final PrinterProfile PROFILE = PrinterProfile.HSPOS_HS_C830ULWB;

  private static List<ReceiptLine> print(PrintableOrder order, ReceiptOptions options) {
    return CustomerReceipt.lines(
        order, STORE, options, new ReceiptWriter(ReceiptCharset.ASCII, PROFILE));
  }

  private static List<String> text(PrintableOrder order, ReceiptOptions options) {
    return print(order, options).stream().map(ReceiptLine::text).toList();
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
        .contains(" James D. - (484) 753-2984")
        .noneMatch(line -> line.toUpperCase(Locale.ROOT).contains("DOE"));
  }

  @Test
  void lines_driverNote_hidesWithTheAddress() {
    ReceiptOptions options =
        new ReceiptOptions("", "", false, false, Set.of(ReceiptSection.DELIVERY_ADDRESS));

    assertThat(text(delivery(), options))
        .contains(" DROP-OFF: LEAVE AT DOOR")
        .noneMatch(line -> line.contains("Gate code"));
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
    String receipt = String.join("\n", text(delivery()));

    assertThat(receipt)
        .containsPattern("(?m)^MAKALU PIZZA$")
        .contains("123 Main St, Allentown, PA 18101", "(484) 753-2984")
        .containsPattern("(?m)^\\*\\* DELIVERY \\*\\*$")
        .containsPattern("(?m)^#ORDER-00002$")
        .containsPattern("(?m)^JAMES D\\. +- +Oct 13, 9:27 PM$")
        .containsPattern("(?m)^ DELIVER BY 9:57 PM$")
        .containsPattern("(?m)^ James D\\. - \\(484\\) 753-2984$")
        .containsPattern("(?m)^ 123 Oak Ave, Apt 4, Allentown, PA 18101$")
        .containsPattern("(?m)^ DROP-OFF: LEAVE AT DOOR$")
        .containsPattern("(?m)^ DRIVER: Gate code 1234$")
        .containsPattern("(?m)^ NOTE: Ring the side door$")
        .containsPattern("(?m)^ 1x FRIED CALAMARI +\\$12\\.95$")
        .containsPattern("(?m)^ 3 ITEMS$")
        .containsPattern("(?m)^ TOTAL +\\$32\\.81$")
        .containsPattern("(?m)^Thank you for your order, James!$");
    assertThat(text(delivery())).allMatch(line -> line.length() <= 44);
  }

  @Test
  void lines_addOnPrices_areSplitOutSoTheColumnAddsUp() {
    List<String> lines = text(delivery());

    // 2 x (9.00 - 0.50) = 17.00, plus 2 x 0.50 = 1.00, which is 2 x 9.00.
    assertThat(lines)
        .contains(" 2x CHICKEN MOMO" + " ".repeat(22) + "$17.00", "      + Steamed")
        .contains("      + Extra sauce" + " ".repeat(20) + "$1.00", "      NOTE: no cilantro");
  }

  @Test
  void lines_addOnsWorthMoreThanTheItem_printThePlainItemPrice() {
    PrintableItem odd =
        new PrintableItem("Soup", 1, usd("1.00"), List.of(new AddOn("Bread", usd("2.00"))), "");

    List<String> lines = text(with(delivery(), b -> b.items(List.of(odd))));

    assertThat(lines).contains(" 1x SOUP" + " ".repeat(31) + "$1.00", "      + Bread");
  }

  @Test
  void lines_paidOrder_printsTheStampWhiteOnBlackAcrossTheLine() {
    ReceiptLine stamp =
        print(delivery(), ReceiptOptions.DEFAULT).stream()
            .filter(line -> line.text().contains("DO NOT CHARGE"))
            .findFirst()
            .orElseThrow();

    assertThat(stamp.style().inverted()).isTrue();
    assertThat(stamp.text())
        .hasSize(44)
        .isEqualTo(" ".repeat(8) + "PAID ONLINE - DO NOT CHARGE" + " ".repeat(9));
  }

  @Test
  void lines_cashPickup_asksToCollectCashAndShowsTheCustomer() {
    List<String> lines = text(pickup());

    assertThat(lines).anyMatch(line -> line.strip().equals("COLLECT $22.68 CASH"));
    assertThat(lines).contains("** PICKUP **", " CUSTOMER", " Alex - (718) 555-0142");
    assertThat(lines).noneMatch(line -> line.contains("DELIVER TO"));
  }

  @Test
  void lines_pendingPayment_asksStaffToCheck() {
    assertThat(text(with(pickup(), b -> b.payment(PaymentState.PENDING))))
        .anyMatch(line -> line.contains("PAYMENT PENDING - CHECK BEFORE HANDOFF"));
  }

  @Test
  void lines_dueOnAnotherDay_showsTheDate() {
    assertThat(text(PrintableOrders.longOrder())).contains(" READY BY Oct 15, 12:00 PM");
  }

  @Test
  void lines_unknownDueTime_printsNoDueLine() {
    assertThat(text(with(delivery(), b -> b.due(DueTime.UNKNOWN))))
        .noneMatch(line -> line.contains(" BY ") || line.contains("READY IN"));
  }

  @Test
  void lines_handToCustomer_printsTheDropOff() {
    PrintableOrder order =
        with(delivery(), b -> b.delivery(new Delivery(List.of(), Dropoff.HAND_TO_CUSTOMER, "")));

    assertThat(text(order))
        .contains(" DROP-OFF: HAND TO CUSTOMER")
        .noneMatch(line -> line.startsWith(" DRIVER:"));
  }

  @Test
  void lines_deliveryWithoutDropOff_printsNoDropOffBlock() {
    PrintableOrder order =
        with(
            delivery(),
            b -> b.delivery(new Delivery(List.of("1 Elm St"), Dropoff.UNSPECIFIED, "")));

    assertThat(text(order)).noneMatch(line -> line.contains("DROP-OFF"));
  }

  @Test
  void lines_anonymousDeliveryWithoutAddress_skipsTheContactBlock() {
    PrintableOrder order =
        with(
            delivery(),
            b -> b.customer(new Customer("", "")).delivery(PrintableOrder.Delivery.NONE));

    List<String> lines = text(order);

    assertThat(lines).noneMatch(line -> line.contains("DELIVER TO"));
    assertThat(lines).contains("Thank you for your order!", "Oct 13, 9:27 PM");
  }

  @Test
  void lines_deliveryWithAddressOnly_printsTheAddress() {
    PrintableOrder order = with(delivery(), b -> b.customer(new Customer("", "")));

    assertThat(text(order))
        .containsSubsequence(" DELIVER TO", " 123 Oak Ave, Apt 4, Allentown, PA 18101");
  }

  @Test
  void lines_pickupWithoutPhone_printsNoCustomerBlock() {
    assertThat(text(with(pickup(), b -> b.customer(new Customer("Alex", "")))))
        .noneMatch(line -> line.equals(" CUSTOMER"));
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

    List<ReceiptLine> lines = print(delivery(), options);
    String receipt = String.join("\n", lines.stream().map(ReceiptLine::text).toList());

    assertThat(receipt)
        .contains("Order online at makalupizza.com", "See you soon!")
        .containsPattern("JAMES DOE +- +Oct 13")
        .doesNotContain("Thank you", "123 Main St", "DELIVER TO", "DO NOT CHARGE")
        .doesNotContain("Subtotal", "no cilantro")
        .containsPattern("TOTAL +\\$32\\.81");
    assertThat(lines)
        .contains(new ReceiptLine(" 1x FRIED CALAMARI", LineStyle.NORMAL.withBold().withTall()));
  }

  @Test
  void lines_everyOptionalSectionHidden_keepsOrderEssentials() {
    List<String> lines =
        text(delivery(), new ReceiptOptions("", "", false, false, Set.of(ReceiptSection.values())));

    assertThat(lines)
        .contains("MAKALU PIZZA", "** DELIVERY **", "JAMES D.", " 1x FRIED CALAMARI")
        .noneMatch(line -> line.contains("(484)") || line.contains("9:27") || line.contains("NOTE"))
        .noneMatch(line -> line.contains("DELIVER BY") || line.contains("+ Extra sauce  "));
  }

  @Test
  void lines_addOnPricesHidden_keepsThemInTheItemPrice() {
    ReceiptOptions options =
        new ReceiptOptions("", "", false, false, Set.of(ReceiptSection.ADD_ON_PRICES));

    assertThat(text(delivery(), options))
        .contains(" 2x CHICKEN MOMO" + " ".repeat(22) + "$18.00", "      + Extra sauce");
  }

  @Test
  void lines_longOrderNumber_dropsToNormalWidth() {
    ReceiptLine number =
        print(PrintableOrders.longOrder(), ReceiptOptions.DEFAULT).stream()
            .filter(line -> line.text().startsWith("#"))
            .findFirst()
            .orElseThrow();

    assertThat(number.style().wide()).isFalse();
  }

  @Test
  void lines_storeWithWebsite_printsIt() {
    PrintableStore store = new PrintableStore("Makalu", List.of(), "", "makalupizza.com");

    List<ReceiptLine> lines =
        CustomerReceipt.lines(
            pickup(),
            store,
            ReceiptOptions.DEFAULT,
            new ReceiptWriter(ReceiptCharset.ASCII, PROFILE));

    assertThat(lines).extracting(ReceiptLine::text).contains("makalupizza.com");
  }

  @Test
  void lines_feesThatAreZero_printNoLine() {
    assertThat(text(pickup()))
        .doesNotContain(" Delivery fee")
        .doesNotContain(" Restaurant fee")
        .doesNotContain(" Service fee")
        .doesNotContain(" Credit card surcharge")
        .contains(" Tax" + " ".repeat(35) + "$1.68");
  }

  @Test
  void lines_breakdownWithEveryFee_printsEachLineAndTheRefund() {
    assertThat(text(PrintableOrders.refunded()))
        .contains(" Delivery fee" + " ".repeat(26) + "$3.99")
        .contains(" Restaurant fee" + " ".repeat(24) + "$1.50")
        .contains(" Service fee" + " ".repeat(27) + "$1.00")
        .contains(" Credit card surcharge" + " ".repeat(17) + "$0.35")
        .contains(" Discount" + " ".repeat(29) + "-$5.00")
        .contains(" Tip" + " ".repeat(35) + "$4.00")
        .contains(" REFUNDED" + " ".repeat(28) + "-$12.95");
  }

  @Test
  void dropoffText_unspecified_isEmpty() {
    assertThat(CustomerReceipt.dropoffText(Dropoff.UNSPECIFIED)).isEmpty();
  }

  @Test
  void itemCount_addsQuantities() {
    assertThat(delivery().itemCount()).isEqualTo(3);
  }

  @Test
  void lines_anonymousOrderWithoutPlacedTime_printsNoByline() {
    PrintableOrder order = with(PrintableOrders.pickup(), b -> b.customer(new Customer("", "")));
    ReceiptOptions options =
        new ReceiptOptions("", "", false, false, Set.of(ReceiptSection.PLACED_TIME));

    List<String> lines = text(order, options);

    assertThat(lines.get(lines.indexOf("#1042") + 1)).startsWith("====");
  }

  @Test
  void lines_cateringOrder_saysSoAboveTheFulfillment() {
    assertThat(print(with(delivery(), b -> b.catering()), ReceiptOptions.DEFAULT))
        .extracting(ReceiptLine::text)
        .containsSubsequence("CATERING", "** DELIVERY **");
  }
}

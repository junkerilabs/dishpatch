package dev.manish.dishpatch.printing.domain;

import static dev.manish.dishpatch.printing.domain.PrintDocument.CUSTOMER_RECEIPT;
import static dev.manish.dishpatch.printing.domain.PrintDocument.KITCHEN_TICKET;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Which printers a document goes to (KAN-290). */
class PrintRoutingTest {

  private final Printer kitchen = printer("Kitchen", PrinterRole.KITCHEN);
  private final Printer counter = printer("Counter", PrinterRole.RECEIPT);

  @Test
  void printersFor_eachDocument_areThoseOfItsRole() {
    Printer grill = TestPrinters.claimed(printer("Grill", PrinterRole.KITCHEN));
    List<Printer> all =
        List.of(TestPrinters.claimed(kitchen), TestPrinters.claimed(counter), grill);

    assertThat(PrintRouting.printersFor(KITCHEN_TICKET, all)).containsExactly(kitchen, grill);
    assertThat(PrintRouting.printersFor(CUSTOMER_RECEIPT, all)).containsExactly(counter);
  }

  @Test
  void printersFor_theOnlyPrinter_printsEverything() {
    List<Printer> only = List.of(TestPrinters.claimed(kitchen));

    assertThat(PrintRouting.printersFor(KITCHEN_TICKET, only)).containsExactly(kitchen);
    assertThat(PrintRouting.printersFor(CUSTOMER_RECEIPT, only)).containsExactly(kitchen);
  }

  /** The receipt printer is there but not claimed yet: receipts wait for it, not the kitchen. */
  @Test
  void printersFor_anUnclaimedPrinterOfTheRole_isNone() {
    List<Printer> all = List.of(TestPrinters.claimed(kitchen), counter);

    assertThat(PrintRouting.printersFor(CUSTOMER_RECEIPT, all)).isEmpty();
    assertThat(PrintRouting.printersFor(KITCHEN_TICKET, all)).containsExactly(kitchen);
  }

  @Test
  void printersFor_severalPrintersOfTheOtherRoleOnly_isNone() {
    List<Printer> all =
        List.of(
            TestPrinters.claimed(kitchen),
            TestPrinters.claimed(printer("Grill", PrinterRole.KITCHEN)));

    assertThat(PrintRouting.printersFor(CUSTOMER_RECEIPT, all)).isEmpty();
  }

  @Test
  void printersFor_noPrinters_isNone() {
    assertThat(PrintRouting.printersFor(KITCHEN_TICKET, List.of())).isEmpty();
    assertThat(PrintRouting.printersFor(KITCHEN_TICKET, List.of(kitchen))).isEmpty();
  }

  private static Printer printer(String name, PrinterRole role) {
    return new Printer(UUID.randomUUID(), name, name, role);
  }
}

package dev.manish.dishpatch.printing.domain;

import java.util.List;

/**
 * Which of a location's printers print a document (KAN-290): kitchen tickets go to kitchen printers
 * and receipts to receipt printers. A document never goes to a printer of the other role while the
 * location has more than one printer, so a receipt with a customer's address doesn't come out in
 * the kitchen because the receipt printer was removed or isn't claimed yet. A location with a
 * single printer has nowhere else to print, so that printer prints everything.
 */
public final class PrintRouting {

  /** Static access only. */
  private PrintRouting() {}

  /**
   * The printers a document goes to.
   *
   * @param document an order document, not a test page
   * @param atLocation every printer of the location, claimed or not
   * @return the claimed printers that print it, or none
   */
  public static List<Printer> printersFor(PrintDocument document, List<Printer> atLocation) {
    PrinterRole role =
        document == PrintDocument.KITCHEN_TICKET ? PrinterRole.KITCHEN : PrinterRole.RECEIPT;
    return atLocation.stream()
        .filter(Printer::isClaimed)
        .filter(printer -> printer.getRole() == role || atLocation.size() == 1)
        .toList();
  }
}

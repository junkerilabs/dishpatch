package dev.manish.dishpatch.printing.domain;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;

/**
 * How a location prints its orders. The values are checked here rather than by request validation,
 * so a caller who may not change them is refused before its input is read.
 *
 * @param autoPrint when orders print on their own
 * @param customerCopies customer receipts per order, 0 to 5; 0 prints none
 * @param kitchenCopies kitchen tickets per order, 0 to 5; 0 prints none
 * @param charset how text becomes printer bytes
 * @param codeTable the printer's ESC t table for Windows-1252, 0 to 255
 * @param receipt what the location changes about its customer receipt
 */
public record PrintOptions(
    AutoPrint autoPrint,
    Integer customerCopies,
    Integer kitchenCopies,
    ReceiptCharset charset,
    Integer codeTable,
    ReceiptOptions receipt) {

  /** The most copies of one document per order. */
  public static final int MAX_COPIES = 5;

  /** The longest extra header or footer line. */
  public static final int MAX_RECEIPT_TEXT_LENGTH = 200;

  /**
   * What a location prints before it changes anything: one customer receipt as soon as the order is
   * placed, no kitchen ticket, plain ASCII, as the legacy backend did.
   */
  public static final PrintOptions DEFAULT =
      new PrintOptions(
          AutoPrint.ON_PLACED,
          1,
          0,
          ReceiptCharset.ASCII,
          PrinterProfile.HSPOS_HS_C830ULWB.defaultCodeTable(),
          ReceiptOptions.DEFAULT);

  /** Refuses a missing or out-of-range value. */
  public PrintOptions {
    required(autoPrint, "autoPrint");
    range(customerCopies, "customerCopies", MAX_COPIES);
    range(kitchenCopies, "kitchenCopies", MAX_COPIES);
    required(charset, "charset");
    range(codeTable, "codeTable", 255);
    required(receipt, "receipt");
    if (receipt.headerText().length() > MAX_RECEIPT_TEXT_LENGTH
        || receipt.footerText().length() > MAX_RECEIPT_TEXT_LENGTH) {
      throw invalid(
          "receipt.headerText and receipt.footerText must be at most %d characters."
              .formatted(MAX_RECEIPT_TEXT_LENGTH));
    }
  }

  /** Refuses a missing value. */
  private static void required(Object value, String field) {
    if (value == null) {
      throw invalid("%s is required.".formatted(field));
    }
  }

  /** Refuses a missing value or one outside 0 to {@code max}. */
  private static void range(Integer value, String field, int max) {
    if (value == null || value < 0 || value > max) {
      throw invalid("%s must be from 0 to %d.".formatted(field, max));
    }
  }

  /** The validation failure for one value. */
  private static DomainException invalid(String detail) {
    return new DomainException(PlatformErrorCode.VALIDATION_FAILED, detail);
  }
}

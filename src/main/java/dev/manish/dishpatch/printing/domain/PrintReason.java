package dev.manish.dishpatch.printing.domain;

/** Why a document was printed. */
public enum PrintReason {
  /** The location prints orders by itself when they are placed or accepted. */
  AUTOMATIC,
  /** A staff member asked to print an order again, or a drawer report. */
  REPRINT,
  /** A manager asked for a test page. */
  TEST,
  /**
   * A manager added a printer or asked for a new claim code (KAN-269). The page is never recorded
   * as a print job, since how it went would say whether the printer exists.
   */
  CLAIM_CODE,
  /**
   * Cash goes in or out of a till's drawer that is plugged into a printer (KAN-377). The printer
   * opens it and prints nothing, so nothing is recorded.
   */
  OPEN_DRAWER
}

package dev.manish.dishpatch.printing.domain;

/** Why a document was printed. */
public enum PrintReason {
  /** The location prints orders by itself when they are placed or accepted. */
  AUTOMATIC,
  /** A staff member asked to print an order again. */
  REPRINT,
  /** A manager asked for a test page. */
  TEST
}

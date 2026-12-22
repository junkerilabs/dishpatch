package dev.manish.dishpatch.printing.domain;

import java.time.Duration;
import java.time.Instant;

/** Printers for tests that need one that is set up and claimed (KAN-269). */
public final class TestPrinters {

  /** Static access only. */
  private TestPrinters() {}

  /**
   * Claims a printer the way a manager does, with the code it printed.
   *
   * @param printer an unclaimed printer
   * @return the same printer, claimed
   */
  public static Printer claimed(Printer printer) {
    Instant now = Instant.now();
    printer.startClaim("12345678", now.plus(Duration.ofMinutes(15)));
    printer.claim("12345678", now);
    return printer;
  }
}

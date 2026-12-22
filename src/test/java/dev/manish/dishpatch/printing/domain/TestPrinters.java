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
    printer.startClaim("test-code-hash", now.plus(Duration.ofMinutes(15)));
    printer.claim(hash -> true, now);
    return printer;
  }
}

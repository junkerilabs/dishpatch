package dev.manish.dishpatch.printing;

import java.util.Optional;
import java.util.UUID;

/** Says whether a printer of the bound restaurant is offline. */
public interface OfflinePrinters {

  /**
   * A printer that lost its connection and is not back yet.
   *
   * @param printerId the printer
   * @return the printer, or empty when it is back or gone
   */
  Optional<OfflinePrinter> find(UUID printerId);

  /**
   * A printer that is offline.
   *
   * @param locationId its location
   * @param name what staff call it
   */
  record OfflinePrinter(UUID locationId, String name) {}
}

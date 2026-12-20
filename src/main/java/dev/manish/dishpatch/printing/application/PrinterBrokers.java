package dev.manish.dishpatch.printing.application;

import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Picks the MQTT broker that reaches a location's printers. Every location uses the platform broker
 * for now, with a login for each printer. A restaurant's own broker (KAN-210, after go-live) plugs
 * in here, so nothing else in printing has to change.
 */
@Component
public class PrinterBrokers {

  private final ObjectProvider<PrintJobs> platform;

  /**
   * Creates the lookup.
   *
   * @param platform sends jobs through the platform broker; absent when printing is turned off
   */
  public PrinterBrokers(ObjectProvider<PrintJobs> platform) {
    this.platform = platform;
  }

  /**
   * The broker for one location's printers.
   *
   * @param locationId the location
   * @return the jobs sender, or empty when printing is turned off
   */
  public Optional<PrintJobs> forLocation(UUID locationId) {
    return Optional.ofNullable(platform.getIfAvailable());
  }
}

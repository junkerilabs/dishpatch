package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.printing.infrastructure.LocationBrokerRepository;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Picks the MQTT broker that reaches a location's printers: its own when it has one (KAN-210), and
 * the platform's otherwise. A location's own broker is never replaced by the platform's while it is
 * down, because its printers don't listen there.
 */
@Component
public class PrinterBrokers {

  private final ObjectProvider<PrintJobs> platform;
  private final ObjectProvider<OwnBrokerConnections> own;
  private final LocationBrokerRepository brokers;

  /**
   * Creates the lookup.
   *
   * @param platform sends jobs through the platform broker; absent when printing is turned off
   * @param own the connections to locations' own brokers; absent when printing is turned off
   * @param brokers which locations have their own broker
   */
  public PrinterBrokers(
      ObjectProvider<PrintJobs> platform,
      ObjectProvider<OwnBrokerConnections> own,
      LocationBrokerRepository brokers) {
    this.platform = platform;
    this.own = own;
    this.brokers = brokers;
  }

  /**
   * The broker for one location's printers.
   *
   * @param locationId the location, of the current tenant
   * @return the jobs sender, or empty when printing is turned off
   */
  public Optional<PrintJobs> forLocation(UUID locationId) {
    PrintJobs shared = platform.getIfAvailable();
    if (shared == null) {
      return Optional.empty();
    }
    return Optional.of(
        brokers
            .findByLocationId(locationId)
            .map(broker -> own.getObject().through(broker))
            .orElse(shared));
  }
}

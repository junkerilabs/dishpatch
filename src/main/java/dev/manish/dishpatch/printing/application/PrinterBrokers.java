package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.printing.domain.LocationBroker;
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
   * The broker that reaches a location's printers.
   *
   * @param jobs sends jobs through it
   * @param ownBrokerId the location's own broker, or empty for the platform's
   */
  public record Route(PrintJobs jobs, Optional<UUID> ownBrokerId) {}

  /**
   * The broker for one location's printers.
   *
   * @param locationId the location, of the current tenant
   * @return the broker, or empty when printing is turned off
   */
  public Optional<Route> forLocation(UUID locationId) {
    PrintJobs shared = platform.getIfAvailable();
    if (shared == null) {
      return Optional.empty();
    }
    return Optional.of(
        brokers
            .findByLocationId(locationId)
            .map(broker -> new Route(own.getObject().through(broker), Optional.of(broker.getId())))
            .orElseGet(() -> new Route(shared, Optional.empty())));
  }

  /**
   * Whether a location still uses a broker. It can't move away from its own broker before the
   * caller's transaction ends.
   *
   * @param locationId the location, of the current tenant
   * @param route the broker, as {@link #forLocation} found it
   * @return whether the location uses it now
   */
  boolean stillUses(UUID locationId, Route route) {
    return brokers
        .lockByLocationId(locationId)
        .map(LocationBroker::getId)
        .equals(route.ownBrokerId());
  }
}

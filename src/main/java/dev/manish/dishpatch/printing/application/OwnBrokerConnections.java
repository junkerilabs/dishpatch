package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.printing.domain.LocationBroker;
import dev.manish.dishpatch.printing.infrastructure.BrokerAddresses;
import dev.manish.dishpatch.printing.infrastructure.LocationBrokerRepository;
import dev.manish.dishpatch.printing.infrastructure.MqttPrinterConnection;
import dev.manish.dishpatch.printing.infrastructure.PrinterSightings;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * This instance's connections to locations' own printer brokers (KAN-210): one per location, open
 * for as long as the location uses its broker, so the printers' heartbeats are read as they are
 * from the platform's broker. A regular check opens what is missing, replaces a connection whose
 * settings changed and closes one whose location went back to the platform's broker. Printing does
 * not wait for that check: it opens the connection for the settings it finds.
 */
@Component
@ConditionalOnBooleanProperty("dishpatch.printing.enabled")
public class OwnBrokerConnections implements SmartLifecycle {

  private static final Logger LOG = LoggerFactory.getLogger(OwnBrokerConnections.class);

  private final Map<UUID, Open> connections = new ConcurrentHashMap<>();
  private final LocationBrokerRepository brokers;
  private final BrokerPasswords passwords;
  private final BrokerAddresses addresses;
  private final PrintingSettings settings;
  private final PrintJobs platform;
  private final PrinterSightings sightings;
  private final TenantJdbc jdbc;
  private final Clock clock;
  private volatile boolean running;

  /**
   * Creates the connections' keeper; it connects when the application starts.
   *
   * @param brokers reads a location's broker
   * @param passwords decrypts the brokers' passwords
   * @param addresses looks up and vets the brokers' addresses
   * @param settings the platform's timeouts
   * @param platform sends jobs through the platform's broker, and makes the same for another one
   * @param sightings records the printers' messages
   * @param jdbc lists every location's broker
   * @param clock tells when a connection was opened
   */
  OwnBrokerConnections(
      LocationBrokerRepository brokers,
      BrokerPasswords passwords,
      BrokerAddresses addresses,
      PrintingSettings settings,
      PrintJobs platform,
      PrinterSightings sightings,
      TenantJdbc jdbc,
      Clock clock) {
    this.brokers = brokers;
    this.passwords = passwords;
    this.addresses = addresses;
    this.settings = settings;
    this.platform = platform;
    this.sightings = sightings;
    this.jdbc = jdbc;
    this.clock = clock;
  }

  /**
   * An open connection and the settings it was opened with: the row, which is a new one when a
   * location goes back to the platform's broker and then uses its own again, and its version.
   */
  private record Open(
      UUID brokerId,
      long version,
      Instant openedAt,
      MqttPrinterConnection connection,
      PrintJobs jobs) {

    boolean isCurrent(UUID id, long newest) {
      return brokerId.equals(id) && version >= newest;
    }
  }

  /** A location's broker as listed across tenants. */
  private record InUse(UUID id, UUID tenantId, UUID locationId, long version) {}

  /**
   * Sends jobs through a location's own broker. When the broker cannot even be looked up, the
   * sender reports every job as not received, as it does for a broker that is down.
   *
   * @param broker the location's broker, of the current tenant
   * @return the jobs sender
   */
  PrintJobs through(LocationBroker broker) {
    try {
      Open open = open(broker);
      open.connection().awaitFirstSubscription(settings.ackTimeout());
      return open.jobs();
    } catch (RuntimeException e) {
      warn(broker.getLocationId(), e);
      // Never started, so it refuses every job at once.
      PrintingSettings unusable = settings.forOwnBroker(broker.server(), "not used");
      return platform.through(
          new MqttPrinterConnection(unusable, message -> {}, cpuId -> false), unusable);
    }
  }

  /** Brings the open connections in line with the brokers locations use now. */
  @Scheduled(fixedDelayString = "${dishpatch.printing.own-brokers.check-interval}")
  void check() {
    if (!running) {
      return;
    }
    Instant started = clock.instant();
    List<InUse> inUse =
        jdbc.acrossTenants("select id, tenant_id, location_id, version from location_brokers")
            .query(InUse.class)
            .list();
    var locations = inUse.stream().map(InUse::locationId).collect(Collectors.toSet());
    connections.forEach((locationId, open) -> {
      // One opened after the list was read belongs to a broker that was only just saved.
      if (!locations.contains(locationId) && open.openedAt().isBefore(started)) {
        close(locationId, open);
      }
    });
    inUse.stream().filter(this::isMissing).forEach(this::openListed);
  }

  private boolean isMissing(InUse listed) {
    Open open = connections.get(listed.locationId());
    return open == null || !open.isCurrent(listed.id(), listed.version());
  }

  // The tenant scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  private void openListed(InUse listed) {
    try (TenantContext.Scope tenant = TenantContext.open(listed.tenantId())) {
      brokers.findByLocationId(listed.locationId()).ifPresent(this::open);
    } catch (RuntimeException e) {
      // One restaurant's broker never keeps the others' from being opened; the next check retries.
      warn(listed.locationId(), e);
    }
  }

  /** The connection for these settings, opened now if the location has none or an older one. */
  private Open open(LocationBroker broker) {
    return connections.compute(
        broker.getLocationId(),
        (locationId, current) -> {
          if (current != null && current.isCurrent(broker.getId(), broker.getVersion())) {
            return current;
          }
          Open replacement = connect(broker);
          if (current != null) {
            current.connection().stop();
          }
          return replacement;
        });
  }

  private Open connect(LocationBroker broker) {
    UUID locationId = broker.getLocationId();
    PrintingSettings own =
        settings.forOwnBroker(
            broker.server(), passwords.decrypt(broker.getPasswordEncrypted(), locationId));
    // The restaurant controls what is sent on its broker, so its messages count only for the
    // printers of this location.
    MqttPrinterConnection connection =
        new MqttPrinterConnection(
            own,
            message -> sightings.record(message, locationId),
            cpuId -> sightings.isClaimed(cpuId, locationId),
            () -> addresses.resolve(own));
    connection.start();
    LOG.info("Opened the connection to location {}'s own printer broker", locationId);
    return new Open(
        broker.getId(),
        broker.getVersion(),
        clock.instant(),
        connection,
        platform.through(connection, own));
  }

  private void close(UUID locationId, Open closing) {
    connections.computeIfPresent(
        locationId,
        (id, current) -> {
          if (!current.equals(closing)) {
            return current;
          }
          current.connection().stop();
          LOG.info("Closed the connection to location {}'s own printer broker", locationId);
          return null;
        });
  }

  private static void warn(UUID locationId, RuntimeException cause) {
    LOG.warn("Could not open location {}'s own printer broker: {}", locationId, cause.getMessage());
  }

  /** Lets the regular check open the connections, so a slow broker never holds up the start. */
  @Override
  public void start() {
    running = true;
  }

  @Override
  public void stop() {
    running = false;
    connections.forEach(this::close);
  }

  @Override
  public boolean isRunning() {
    return running;
  }
}

package dev.manish.dishpatch.printing.application;

import static java.util.Objects.requireNonNull;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.printing.domain.BrokerServer;
import dev.manish.dishpatch.printing.domain.LocationBroker;
import dev.manish.dishpatch.printing.domain.PrintingErrorCode;
import dev.manish.dishpatch.printing.infrastructure.BrokerCheck;
import dev.manish.dishpatch.printing.infrastructure.LocationBrokerRepository;
import dev.manish.dishpatch.printing.infrastructure.PrinterClaims;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Switches a location between the platform's printer broker and its own (KAN-210). Nothing is saved
 * until a connection test passed, so printing never moves to a broker that does not work. The
 * password is encrypted before it is stored and never shown back.
 */
@Service
public class OwnBrokers {

  /** The longest password a broker's account may have. */
  public static final int MAX_PASSWORD_LENGTH = 200;

  private static final Logger LOG = LoggerFactory.getLogger(OwnBrokers.class);

  private final LocationBrokerRepository brokers;
  private final PrinterClaims claims;
  private final Locations locations;
  private final BrokerPasswords passwords;
  private final BrokerCheck check;
  private final PrintingSettings settings;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate transaction;

  /**
   * Creates the service.
   *
   * @param brokers reads and saves locations' brokers
   * @param claims moves or ends the printers' claims when a location switches
   * @param locations tells whether a location exists
   * @param passwords encrypts and decrypts their passwords
   * @param check tests a broker
   * @param settings the platform's timeouts
   * @param events records each change in the audit log
   * @param transactions reads before and saves after the test, which runs outside any transaction
   */
  OwnBrokers(
      LocationBrokerRepository brokers,
      PrinterClaims claims,
      Locations locations,
      BrokerPasswords passwords,
      BrokerCheck check,
      PrintingSettings settings,
      ApplicationEventPublisher events,
      PlatformTransactionManager transactions) {
    this.brokers = brokers;
    this.claims = claims;
    this.locations = locations;
    this.passwords = passwords;
    this.check = check;
    this.settings = settings;
    this.events = events;
    this.transaction = new TransactionTemplate(transactions);
  }

  /**
   * The broker a location prints through and the version a change must name.
   *
   * @param server its own broker, or empty for the platform's
   * @param version 0 for the platform's; for its own, the row version plus one
   */
  public record Current(Optional<BrokerServer> server, long version) {}

  /**
   * Reads which broker a location prints through.
   *
   * @param locationId the location
   * @return its own broker, without the password, or none
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such active location
   */
  @Transactional(readOnly = true)
  public Current get(UUID locationId) {
    return read(locationId);
  }

  private Current read(UUID locationId) {
    Optional<LocationBroker> broker = find(locationId);
    return new Current(broker.map(LocationBroker::server), version(broker));
  }

  /**
   * Tests a broker and, when it works, prints this location through it from now on. It may take
   * some seconds, while the broker is tested.
   *
   * @param locationId the location
   * @param precondition the version the caller last read; 0 while it uses the platform's broker
   * @param server the broker
   * @param password its password, or empty to keep the saved one for the same server and account
   * @return the broker now in use and its version
   * @throws DomainException {@code VALIDATION_FAILED} when the password is too long, {@code
   *     NOT_FOUND} when the tenant has no such active location, {@code PRECONDITION_FAILED} when
   *     the broker changed since the caller read it, {@code PRINTER_BROKER_PASSWORD_REQUIRED} when
   *     no saved password fits, and {@code PRINTER_BROKER_REFUSED} when the test failed
   */
  public Current use(UUID locationId, IfMatch precondition, BrokerServer server, String password) {
    if (password != null && password.length() > MAX_PASSWORD_LENGTH) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED,
          "password must be at most %d characters.".formatted(MAX_PASSWORD_LENGTH));
    }
    String signIn =
        transaction.execute(status -> {
          Optional<LocationBroker> current = find(locationId);
          precondition.check(version(current));
          return password == null || password.isEmpty() ? saved(current, server) : password;
        });
    check.requireWorking(settings.forOwnBroker(server, signIn));
    try {
      return transaction.execute(status -> save(locationId, precondition, server, signIn));
    } catch (DataIntegrityViolationException e) {
      // Another request saved this location's first broker while this one was being tested.
      Current now = requireNonNull(transaction.execute(status -> read(locationId)));
      if (now.version() > 0) {
        throw new DomainException(
            PlatformErrorCode.STALE_VERSION, "The broker was changed by another request.");
      }
      throw e;
    }
  }

  /**
   * Goes back to the platform's broker and forgets the location's own, with its password. The
   * location's printers have to be claimed again: a code printed through a broker the restaurant
   * runs shows nothing on the platform's.
   *
   * @param locationId the location
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such active location
   */
  @Transactional
  public void usePlatform(UUID locationId) {
    requireLocation(locationId);
    brokers
        .lockByLocationId(locationId)
        .ifPresent(broker -> {
          claims.endOnOwnBroker(locationId);
          brokers.delete(broker);
          audit("PRINTER_BROKER_REMOVED", locationId, broker.server());
        });
  }

  /**
   * Encrypts again, with the primary key, every broker password of the current tenant that an older
   * key encrypted. The key rotation job calls this for every tenant (KAN-143).
   *
   * @return how many passwords were encrypted again
   */
  @Transactional
  public int moveToPrimaryKey() {
    return (int) brokers.findAll().stream().filter(passwords::moveToPrimaryKey).count();
  }

  private Current save(
      UUID locationId, IfMatch precondition, BrokerServer server, String password) {
    Optional<LocationBroker> current = find(locationId);
    // Checked again: the broker may have changed during the test.
    precondition.check(version(current));
    String encrypted = passwords.encrypt(password, locationId);
    LocationBroker broker =
        current
            .map(existing -> {
              existing.change(server, encrypted);
              return existing;
            })
            .orElseGet(() -> new LocationBroker(locationId, server, encrypted));
    LocationBroker written = brokers.saveAndFlush(broker);
    claims.moveToOwnBroker(locationId, written.getId());
    audit("PRINTER_BROKER_CHANGED", locationId, server);
    return new Current(Optional.of(written.server()), version(Optional.of(written)));
  }

  /** The saved password, if it was entered for this server and account and can still be read. */
  private String saved(Optional<LocationBroker> current, BrokerServer server) {
    return current
        .filter(broker -> server.takesThePasswordOf(broker.server()))
        .flatMap(this::decrypt)
        .orElseThrow(() ->
            new DomainException(
                PrintingErrorCode.PRINTER_BROKER_PASSWORD_REQUIRED,
                "Enter the broker's password; one is saved only for the same host, port, TLS"
                    + " setting and user name."));
  }

  private Optional<String> decrypt(LocationBroker broker) {
    try {
      return Optional.of(passwords.decrypt(broker.getPasswordEncrypted(), broker.getLocationId()));
    } catch (IllegalStateException e) {
      LOG.warn("Location {}'s printer broker password cannot be read", broker.getLocationId(), e);
      return Optional.empty();
    }
  }

  /** The active location's own broker, if it has one. */
  private Optional<LocationBroker> find(UUID locationId) {
    requireLocation(locationId);
    return brokers.findByLocationId(locationId);
  }

  private void requireLocation(UUID locationId) {
    if (!locations.isActive(locationId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location.");
    }
  }

  /** The version callers see. It starts at 1, so 0 can stand for the platform's broker. */
  private static long version(Optional<LocationBroker> broker) {
    return broker.map(existing -> existing.getVersion() + 1).orElse(0L);
  }

  private void audit(String action, UUID locationId, BrokerServer server) {
    events.publishEvent(
        new AuditEvent(action, AuditEvent.Outcome.SUCCESS, null, "location", locationId.toString())
            .withDetail("%s:%d".formatted(server.host(), server.port())));
  }
}

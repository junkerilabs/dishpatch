package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrintingErrorCode;
import dev.manish.dishpatch.printing.infrastructure.BrokerAccounts;
import dev.manish.dishpatch.printing.infrastructure.BrokerAccounts.BrokerAccountException;
import dev.manish.dishpatch.printing.infrastructure.PrinterSightings;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * Each printer's own login to the platform broker, given and taken back while the broker runs
 * (KAN-293). A manager gets a new password for a printer and types it into the printer; removing
 * the printer takes its login away within a minute ({@link PrinterLoginCleanup}), and a new
 * password stops the old one at once. Logins listed in {@code MQTT_PRINTER_ACCOUNTS} are the
 * broker's own and are not touched here.
 */
@Service
public class PrinterLogins {

  private static final Logger log = LoggerFactory.getLogger(PrinterLogins.class);
  private static final String AUDIT_TARGET = "printer";

  private final Printers printers;
  private final ObjectProvider<BrokerAccounts> accounts;
  private final PrintingSettings settings;
  private final PrinterSightings sightings;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param printers reads the location's printer
   * @param accounts the broker's accounts; absent when printing is turned off
   * @param settings where printers connect
   * @param sightings whether any restaurant has claimed a CPU id
   * @param events records each login given or refused
   */
  public PrinterLogins(
      Printers printers,
      ObjectProvider<BrokerAccounts> accounts,
      PrintingSettings settings,
      PrinterSightings sightings,
      ApplicationEventPublisher events) {
    this.printers = printers;
    this.accounts = accounts;
    this.settings = settings;
    this.sightings = sightings;
    this.events = events;
  }

  /**
   * What a printer signs in to the broker with. The password is shown once and never stored by the
   * application.
   *
   * @param username the printer's CPU id
   * @param password the new password
   * @param host the broker's address
   * @param port the broker's port
   * @param tls whether the printer must use TLS
   */
  public record PrinterLogin(String username, String password, String host, int port, boolean tls) {

    @Override
    public String toString() {
      return "PrinterLogin[username=%s, host=%s, port=%d, tls=%s]"
          .formatted(username, host, port, tls);
    }
  }

  /**
   * Gives a location's printer a new broker password, replacing and disconnecting any login it had.
   * A claimed printer can always get one. A printer not claimed yet gets one only while it has no
   * login, so a restaurant that adds another's CPU id can't sign that printer out; once claimed
   * with the code it prints, it can get a new one at any time.
   *
   * @param locationId the location
   * @param printerId the printer
   * @param requestedBy the manager
   * @return the login, with the password in plain text this once
   * @throws DomainException {@code NOT_FOUND} when the location has no such printer, {@code
   *     PRINTING_OFF} when printing is turned off, {@code PRINTER_LOGIN_EXISTS} when an unclaimed
   *     printer already has a login, and {@code SERVICE_UNAVAILABLE} when the broker can't be
   *     reached
   */
  public PrinterLogin issue(UUID locationId, UUID printerId, UUID requestedBy) {
    Printer printer = printers.get(locationId, printerId).printer();
    BrokerAccounts broker = accounts.getIfAvailable();
    if (broker == null) {
      throw new DomainException(PrintingErrorCode.PRINTING_OFF, "Printing is turned off.");
    }
    String name = printer.getCpuId();
    try {
      String password = OpaqueTokens.generate();
      if (printer.isClaimed()) {
        broker.replace(name, password);
      } else if (claimedByAnyRestaurant(name) || !broker.create(name, password)) {
        // Claimed elsewhere, perhaps with an account from MQTT_PRINTER_ACCOUNTS that the plugin
        // doesn't list, or already given a login: refused either way, so a restaurant that types
        // another's CPU id gets no way to sign in as that printer.
        audit("PRINTER_LOGIN_REFUSED", AuditEvent.Outcome.FAILURE, requestedBy, printerId);
        throw new DomainException(
            PrintingErrorCode.PRINTER_LOGIN_EXISTS,
            "This printer already has a login. Claim it with the code it prints, then get a new"
                + " one; or remove it and add it again a minute later.");
      }
      audit("PRINTER_LOGIN_ISSUED", AuditEvent.Outcome.SUCCESS, requestedBy, printerId);
      return new PrinterLogin(name, password, settings.host(), settings.port(), settings.tls());
    } catch (BrokerAccountException e) {
      log.warn("Giving printer {} a broker login failed: {}", printerId, e.getMessage());
      throw new DomainException(
          PlatformErrorCode.SERVICE_UNAVAILABLE,
          "The printer broker can't be reached; try again in a minute.");
    }
  }

  /**
   * Whether any restaurant has claimed this CPU id. The request's own restaurant is bound to this
   * thread and the database hides other restaurants' rows from it, so the check runs on a thread
   * with none bound, as the printers' status updates do; it reads one yes or no and nothing else.
   */
  private boolean claimedByAnyRestaurant(String cpuId) {
    try (ExecutorService unbound = Executors.newVirtualThreadPerTaskExecutor()) {
      return unbound.submit(() -> sightings.isClaimed(cpuId)).get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while checking a printer's claim", e);
    } catch (ExecutionException e) {
      throw new IllegalStateException("Checking a printer's claim failed", e.getCause());
    }
  }

  private void audit(String action, AuditEvent.Outcome outcome, UUID actor, UUID printerId) {
    events.publishEvent(new AuditEvent(action, outcome, actor, AUDIT_TARGET, printerId.toString()));
  }
}

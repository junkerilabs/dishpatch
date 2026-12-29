package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.printing.domain.Printer;
import dev.manish.dishpatch.printing.domain.PrintingErrorCode;
import dev.manish.dishpatch.printing.infrastructure.BrokerAccounts;
import dev.manish.dishpatch.printing.infrastructure.BrokerAccounts.BrokerAccountException;
import dev.manish.dishpatch.printing.infrastructure.LocationBrokerRepository;
import dev.manish.dishpatch.printing.infrastructure.PrinterClaims;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Each printer's own login to the platform broker, given and taken back while the broker runs
 * (KAN-293). A printer's CPU id is printed on it and proves nothing, so a new printer's first login
 * comes from a platform operator, who has checked whose printer it is; once a restaurant has
 * claimed the printer with the code it prints, its managers can give it a new password. Removing
 * the printer takes its login away within a minute ({@link PrinterLoginCleanup}), and a new
 * password stops the old one at once. Logins listed in {@code MQTT_PRINTER_ACCOUNTS} are the
 * broker's own and are not touched here.
 */
@Service
public class PrinterLogins {

  private static final Logger log = LoggerFactory.getLogger(PrinterLogins.class);
  private static final String AUDIT_TARGET = "printer";
  private static final String CPU_ID_TARGET = "printer_cpu_id";

  /** Whether a CPU id may get its first login on the platform's broker. */
  private enum FirstLogin {
    READY,
    NOT_ADDED,
    CLAIMED
  }

  private final Printers printers;
  private final ObjectProvider<BrokerAccounts> accounts;
  private final PrintingSettings settings;
  private final PrinterClaims claims;
  private final LocationBrokerRepository ownBrokers;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate transactions;

  /**
   * Creates the service.
   *
   * @param printers reads the location's printer
   * @param accounts the broker's accounts; absent when printing is turned off
   * @param settings where printers connect
   * @param claims finds whether any restaurant has added or claimed a CPU id, for operators
   * @param ownBrokers the locations that print through the restaurant's own broker
   * @param events records each login given or refused
   * @param transactions settles whether a login or a claim came first
   */
  public PrinterLogins(
      Printers printers,
      ObjectProvider<BrokerAccounts> accounts,
      PrintingSettings settings,
      PrinterClaims claims,
      LocationBrokerRepository ownBrokers,
      ApplicationEventPublisher events,
      TransactionTemplate transactions) {
    this.printers = printers;
    this.accounts = accounts;
    this.settings = settings;
    this.claims = claims;
    this.ownBrokers = ownBrokers;
    this.events = events;
    this.transactions = transactions;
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
   * Gives a location's claimed printer a new broker password, replacing and disconnecting the login
   * it had. Claiming proved that someone at the restaurant can see the printer, so only a claimed
   * printer gets one here; a new printer's first login comes from {@link #issueFirst}.
   *
   * @param locationId the location
   * @param printerId the printer
   * @param requestedBy the manager
   * @return the login, with the password in plain text this once
   * @throws DomainException {@code NOT_FOUND} when the location has no such printer, {@code
   *     PRINTER_USES_OWN_BROKER} when the location prints through the restaurant's own broker,
   *     {@code PRINTER_NOT_CLAIMED} when it is not claimed yet, {@code PRINTING_OFF} when printing
   *     is turned off, and {@code SERVICE_UNAVAILABLE} when the broker can't be reached
   */
  public PrinterLogin issue(UUID locationId, UUID printerId, UUID requestedBy) {
    Printer printer = printers.get(locationId, printerId).printer();
    if (ownBrokers.findByLocationId(locationId).isPresent()) {
      throw new DomainException(
          PrintingErrorCode.PRINTER_USES_OWN_BROKER,
          "This location prints through your own broker; make the printer's account there.");
    }
    if (!printer.isClaimed()) {
      throw new DomainException(
          PrintingErrorCode.PRINTER_NOT_CLAIMED,
          "A new printer gets its first login from support; claim it with the code it then prints,"
              + " and you can give it a new one here.");
    }
    return replace(printer.getCpuId(), requestedBy, AUDIT_TARGET, printerId.toString());
  }

  /**
   * Gives a printer its first broker login, for a platform operator who has checked whose printer
   * it is. A location that prints through the platform's broker must have added the CPU id, or the
   * clean-up would take the login back. Any login the printer had is replaced, so a printer some
   * restaurant has claimed gets none here: its login is that restaurant's to replace, with {@link
   * #issue}, and no one who merely added the same CPU id elsewhere can cut it off. A claim code
   * printed before this login stops working, so that a claim always follows the login.
   *
   * @param cpuId the printer's CPU id
   * @param operator the operator
   * @return the login, with the password in plain text this once
   * @throws DomainException {@code NOT_FOUND} when no such location has added the CPU id, which is
   *     recorded as refused, {@code PRINTER_ALREADY_CLAIMED} when a restaurant has claimed the
   *     printer, recorded as refused too, {@code PRINTING_OFF} when printing is turned off, and
   *     {@code SERVICE_UNAVAILABLE} when the broker can't be reached
   */
  public PrinterLogin issueFirst(String cpuId, UUID operator) {
    refuseUnlessFirst(cpuId, operator);
    PrinterLogin login = replace(cpuId, operator, CPU_ID_TARGET, cpuId);
    // Again, for a code printed and typed in while the broker was changing the login.
    refuseUnlessFirst(cpuId, operator);
    return login;
  }

  /** Refuses, and records it, unless the CPU id is added and unclaimed; ends its waiting codes. */
  private void refuseUnlessFirst(String cpuId, UUID operator) {
    // Refused outside the transaction, so that recording it is not rolled back with it.
    FirstLogin first = transactions.execute(status -> endWaitingCodes(cpuId, status));
    if (first == FirstLogin.NOT_ADDED) {
      recordRefusal(cpuId, operator, "no location on the platform broker has added this CPU id");
      throw new DomainException(
          PlatformErrorCode.NOT_FOUND,
          "No location on the platform's broker has added a printer with this CPU id.");
    }
    if (first == FirstLogin.CLAIMED) {
      recordRefusal(cpuId, operator, "a restaurant has already claimed this CPU id");
      throw new DomainException(
          PrintingErrorCode.PRINTER_ALREADY_CLAIMED,
          "A restaurant has claimed this printer; give it a new login from inside that"
              + " restaurant.");
    }
  }

  /**
   * Settles who is first when a claim is made at the same moment: a claim that got there first is
   * waited for and wins, and otherwise its code no longer works.
   */
  private FirstLogin endWaitingCodes(String cpuId, TransactionStatus status) {
    int unclaimed = claims.endWaitingCodes(cpuId);
    if (claims.isClaimedOnPlatform(cpuId)) {
      status.setRollbackOnly();
      return FirstLogin.CLAIMED;
    }
    return unclaimed == 0 ? FirstLogin.NOT_ADDED : FirstLogin.READY;
  }

  private void recordRefusal(String cpuId, UUID operator, String reason) {
    events.publishEvent(
        new AuditEvent(
                "PRINTER_LOGIN_REFUSED", AuditEvent.Outcome.FAILURE, operator, CPU_ID_TARGET, cpuId)
            .withDetail(reason));
  }

  /** Replaces the CPU id's login with a new password and records who asked. */
  private PrinterLogin replace(String cpuId, UUID requestedBy, String targetType, String targetId) {
    BrokerAccounts broker = accounts.getIfAvailable();
    if (broker == null) {
      throw new DomainException(PrintingErrorCode.PRINTING_OFF, "Printing is turned off.");
    }
    String password = OpaqueTokens.generate();
    try {
      broker.replace(cpuId, password);
    } catch (BrokerAccountException e) {
      log.warn("Giving printer {} a broker login failed: {}", cpuId, e.getMessage());
      throw new DomainException(
          PlatformErrorCode.SERVICE_UNAVAILABLE,
          "The printer broker can't be reached; try again in a minute.");
    }
    events.publishEvent(
        new AuditEvent(
            "PRINTER_LOGIN_ISSUED", AuditEvent.Outcome.SUCCESS, requestedBy, targetType, targetId));
    return new PrinterLogin(cpuId, password, settings.host(), settings.port(), settings.tls());
  }
}

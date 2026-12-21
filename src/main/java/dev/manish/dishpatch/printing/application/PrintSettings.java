package dev.manish.dishpatch.printing.application;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.printing.domain.PrintOptions;
import dev.manish.dishpatch.printing.domain.PrinterSettings;
import dev.manish.dishpatch.printing.infrastructure.PrinterSettingsRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** How each of the current tenant's locations prints (KAN-140). */
@Service
public class PrintSettings {

  /** The audit action for a change; the target is the location. */
  static final String CHANGED = "PRINTER_SETTINGS_CHANGED";

  private static final String ONE_PER_LOCATION = "uq_printer_settings_tenant_id_location_id";

  private final PrinterSettingsRepository settings;
  private final Locations locations;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param settings reads and saves settings
   * @param locations tells whether a location exists
   * @param events records each change in the audit log
   */
  public PrintSettings(
      PrinterSettingsRepository settings, Locations locations, ApplicationEventPublisher events) {
    this.settings = settings;
    this.locations = locations;
    this.events = events;
  }

  /**
   * A location's options and the version a change must name.
   *
   * @param options the options, the defaults when none are saved
   * @param version 0 for the defaults; for saved options, the row version plus one, so a client
   *     that read the defaults cannot overwrite the first saved options
   */
  public record Saved(PrintOptions options, long version) {}

  /**
   * Reads a location's options.
   *
   * @param locationId the location
   * @return the saved options, or the defaults at version 0
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such active location
   */
  @Transactional(readOnly = true)
  public Saved get(UUID locationId) {
    requireLocation(locationId);
    return settings
        .findByLocationId(locationId)
        .map(PrintSettings::saved)
        .orElse(new Saved(PrintOptions.DEFAULT, 0));
  }

  /**
   * The options a location prints with now, for printing itself. Unlike {@link #get}, it never
   * throws for a missing location, because it runs inside other modules' transactions, such as the
   * one that places an order.
   *
   * @param locationId the location
   * @return the saved options, or the defaults
   */
  public PrintOptions current(UUID locationId) {
    return settings
        .findByLocationId(locationId)
        .map(PrinterSettings::options)
        .orElse(PrintOptions.DEFAULT);
  }

  /**
   * Replaces a location's options. The first change of a location that prints with the defaults
   * names version 0.
   *
   * @param locationId the location
   * @param precondition the version the caller last read
   * @param options the new options, already checked
   * @return the saved options and their new version
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such active location, and
   *     {@code PRECONDITION_FAILED} when the options changed since the caller read them
   */
  @Transactional
  public Saved replace(UUID locationId, IfMatch precondition, PrintOptions options) {
    requireLocation(locationId);
    PrinterSettings saved =
        settings
            .findByLocationId(locationId)
            .map(current -> {
              precondition.check(current.getVersion() + 1);
              current.replace(options);
              return current;
            })
            .orElseGet(() -> {
              precondition.check(0);
              return new PrinterSettings(locationId, options);
            });
    PrinterSettings written;
    try {
      written = settings.saveAndFlush(saved);
    } catch (DataIntegrityViolationException e) {
      // Another request saved this location's first options at the same moment. A clash on an
      // existing row fails the version check instead, which the shared handler answers.
      if (e.getCause() instanceof ConstraintViolationException violation
          && ONE_PER_LOCATION.equals(violation.getConstraintName())) {
        throw new DomainException(
            PlatformErrorCode.STALE_VERSION, "The settings were changed by another request.");
      }
      throw e;
    }
    events.publishEvent(
        new AuditEvent(
            CHANGED, AuditEvent.Outcome.SUCCESS, null, "location", locationId.toString()));
    return saved(written);
  }

  /** The stored options with their version. */
  private static Saved saved(PrinterSettings stored) {
    return new Saved(stored.options(), stored.getVersion() + 1);
  }

  /** Refuses a location the tenant does not have or has archived. */
  private void requireLocation(UUID locationId) {
    if (!locations.isActive(locationId)) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location.");
    }
  }
}

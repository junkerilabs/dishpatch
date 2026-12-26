package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.CateringRules;
import dev.manish.dishpatch.location.domain.CateringSettings;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.infrastructure.CateringSettingsRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What each location accepts as a catering order (KAN-302). Its owner and its managers change it,
 * and every change is in the audit log.
 */
@Service
public class CateringSettingsService {

  private final CateringSettingsRepository settings;
  private final PublicLocationCache locations;
  private final AcceptedPayments payments;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param settings the locations' settings
   * @param locations tells whether a location is active, its time zone and currency
   * @param payments how customers may pay a location now
   * @param events publishes audit events
   */
  CateringSettingsService(
      CateringSettingsRepository settings,
      PublicLocationCache locations,
      AcceptedPayments payments,
      ApplicationEventPublisher events) {
    this.settings = settings;
    this.locations = locations;
    this.payments = payments;
    this.events = events;
  }

  /**
   * A location's settings.
   *
   * @param locationId the location
   * @return the settings; for a location that never set any, the defaults as version 0
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} for an unknown or archived
   *     location
   */
  @Transactional(readOnly = true)
  public Versioned read(UUID locationId) {
    PublicLocation location = locations.get(locationId);
    return settings
        .findByLocationId(locationId)
        .map(stored -> versioned(stored, location))
        .orElse(
            new Versioned(
                CateringRules.DEFAULT, List.of(), location.timeZone(), location.currency(), 0));
  }

  /**
   * A location's settings for the people who change them.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location
   * @return the settings, as {@link #read(UUID)} gives them
   * @throws DomainException as {@link #read(UUID)} does, or with {@link
   *     dev.manish.dishpatch.shared.security.LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} for a
   *     manager of another location
   */
  @Transactional(readOnly = true)
  public Versioned read(StaffMember staff, UUID locationId) {
    staff.requireWorksAt(locationId);
    return read(locationId);
  }

  /**
   * Whether guests can order catering from a location now: it caters, and it can take the online
   * payment every catering order needs (KAN-304).
   *
   * @param locationId the location
   * @return its settings and whether it is open for catering orders
   * @throws DomainException as {@link #read(UUID)} does
   */
  @Transactional(readOnly = true)
  public Terms terms(UUID locationId) {
    Versioned read = read(locationId);
    boolean offered =
        read.rules().enabled()
            && payments.now(locationId, locations.get(locationId).settings()).methods().online();
    return new Terms(offered, read);
  }

  /**
   * Replaces a location's settings.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location
   * @param precondition the version the caller last read
   * @param rules what the location accepts
   * @param hours when it hands catering orders over
   * @return the settings with their new version
   * @throws DomainException as {@link #read(StaffMember, UUID)} does, or with {@link
   *     PlatformErrorCode#PRECONDITION_FAILED} when the settings changed since the caller read
   *     them, or {@link PlatformErrorCode#STALE_VERSION} when another request saves them right now
   */
  @Transactional
  public Versioned change(
      StaffMember staff,
      UUID locationId,
      IfMatch precondition,
      CateringRules rules,
      List<OpeningWindow> hours) {
    staff.requireWorksAt(locationId);
    final PublicLocation location = locations.get(locationId);
    Optional<CateringSettings> stored = settings.findByLocationId(locationId);
    precondition.check(stored.map(CateringSettingsService::tagVersion).orElse(0L));
    CateringSettings changed = stored.orElseGet(() -> new CateringSettings(locationId));
    changed.change(rules, hours);
    // Two first writes at once both find no row; the unique constraint lets one win.
    CateringSettings saved =
        UniqueConstraints.save(
            () -> settings.saveAndFlush(changed),
            "uq_catering_settings_tenant_id_location_id",
            () ->
                new DomainException(
                    PlatformErrorCode.STALE_VERSION,
                    "Another request changed these settings. Read them again."));
    events.publishEvent(
        new AuditEvent(
            "CATERING_SETTINGS_CHANGED",
            AuditEvent.Outcome.SUCCESS,
            staff.userId(),
            "location",
            locationId.toString()));
    return versioned(saved, location);
  }

  // The defaults read as version 0, so a stored row counts from 1 and the two never share a tag.
  private static long tagVersion(CateringSettings stored) {
    return stored.getVersion() + 1;
  }

  private static Versioned versioned(CateringSettings stored, PublicLocation location) {
    return new Versioned(
        stored.getRules(),
        stored.getHours(),
        location.timeZone(),
        location.currency(),
        tagVersion(stored));
  }

  /**
   * A location's settings with their version.
   *
   * @param rules what the location accepts
   * @param hours when it hands catering orders over
   * @param zone the zone the hours are in
   * @param currency the currency of the amounts
   * @param version the version, for a conditional change
   */
  public record Versioned(
      CateringRules rules,
      List<OpeningWindow> hours,
      ZoneId zone,
      Currency currency,
      long version) {}

  /**
   * A location's catering as guests are offered it.
   *
   * @param offered whether it takes catering orders now
   * @param settings its settings
   */
  public record Terms(boolean offered, Versioned settings) {}
}

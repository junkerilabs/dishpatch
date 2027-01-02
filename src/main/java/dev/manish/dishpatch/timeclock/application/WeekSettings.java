package dev.manish.dishpatch.timeclock.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.timeclock.domain.TimeClockSettings;
import dev.manish.dishpatch.timeclock.domain.WeekRules;
import dev.manish.dishpatch.timeclock.infrastructure.TimeClockSettingsRepository;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * How a location counts a week and which breaks its till offers. Managers read it; only an owner
 * changes it, because it decides which hours are overtime.
 */
@Service
public class WeekSettings {

  private final TimeClockSettingsRepository settings;
  private final LocationProfiles locations;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param settings the locations' settings
   * @param locations tells whether a location exists
   * @param events publishes audit events
   */
  WeekSettings(
      TimeClockSettingsRepository settings,
      LocationProfiles locations,
      ApplicationEventPublisher events) {
    this.settings = settings;
    this.locations = locations;
    this.events = events;
  }

  /**
   * A location's settings.
   *
   * @param staff a manager of the location or an owner
   * @param locationId the location
   * @return the settings; for a location that never set any, the defaults as version 0
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} for an unknown location, or
   *     with {@link
   *     dev.manish.dishpatch.shared.security.LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} for a
   *     manager of another location
   */
  @Transactional(readOnly = true)
  public Versioned read(StaffMember staff, UUID locationId) {
    location(staff, locationId);
    return settings
        .findByLocationId(locationId)
        .map(Versioned::of)
        .orElse(new Versioned(WeekRules.DEFAULT, 0));
  }

  /**
   * Replaces a location's settings.
   *
   * @param staff an owner
   * @param locationId the location
   * @param precondition the version the caller last read
   * @param rules the new ones
   * @return the settings with their new version
   * @throws DomainException as {@link #read} does, with {@link LocationScopeErrorCode#OWNERS_ONLY}
   *     for anyone but an owner, or with {@link PlatformErrorCode#PRECONDITION_FAILED} when they
   *     changed since the caller read them
   */
  @Transactional
  public Versioned change(
      StaffMember staff, UUID locationId, IfMatch precondition, WeekRules rules) {
    location(staff, locationId);
    if (!staff.owner()) {
      throw new DomainException(
          LocationScopeErrorCode.OWNERS_ONLY, "Only an owner chooses how the hours are counted");
    }
    Optional<TimeClockSettings> stored = settings.findByLocationId(locationId);
    precondition.check(stored.map(Versioned::of).map(Versioned::version).orElse(0L));
    TimeClockSettings changed = stored.orElseGet(() -> new TimeClockSettings(locationId));
    changed.change(rules);
    TimeClockSettings saved =
        UniqueConstraints.save(
            () -> settings.saveAndFlush(changed),
            "uq_time_clock_settings_tenant_id_location_id",
            () ->
                new DomainException(
                    PlatformErrorCode.STALE_VERSION,
                    "Another request changed these settings. Read them again."));
    events.publishEvent(
        new AuditEvent(
            "TIME_CLOCK_SETTINGS_CHANGED",
            AuditEvent.Outcome.SUCCESS,
            null,
            "location",
            locationId.toString()));
    return Versioned.of(saved);
  }

  /** How a location counts, for the other services of this module. */
  WeekRules of(UUID locationId) {
    return settings
        .findByLocationId(locationId)
        .map(TimeClockSettings::getRules)
        .orElse(WeekRules.DEFAULT);
  }

  /** Whether there still is such a location. */
  boolean exists(UUID locationId) {
    return locations.find(locationId).isPresent();
  }

  /** The location, for someone who may act there. */
  LocationProfile location(StaffMember staff, UUID locationId) {
    staff.requireWorksAt(locationId);
    return locations
        .find(locationId)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such location"));
  }

  /**
   * Settings with their version.
   *
   * @param rules how the location counts
   * @param version the version, 0 for one that never set any
   */
  public record Versioned(WeekRules rules, long version) {

    /** A row's first version is 0 as well, so the tag counts from 1. */
    static Versioned of(TimeClockSettings settings) {
      return new Versioned(settings.getRules(), settings.getVersion() + 1);
    }
  }
}

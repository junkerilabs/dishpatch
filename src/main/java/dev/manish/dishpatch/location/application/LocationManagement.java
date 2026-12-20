package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.SpecialHours;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.location.infrastructure.SpecialHoursRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;

/**
 * Staff use cases for locations: open, read, change, set hours and archive. Every change evicts the
 * storefront's cached copies and is written to the audit log in the same transaction.
 */
public class LocationManagement {

  private static final String TARGET = "location";
  private static final String SLUG_CONSTRAINT = "uq_locations_tenant_id_slug";

  private final LocationRepository locations;
  private final SpecialHoursRepository specialHours;
  private final ApplicationEventPublisher events;

  /**
   * Creates the use cases.
   *
   * @param locations the location table
   * @param specialHours the special hours table
   * @param events publishes audit events
   */
  public LocationManagement(
      LocationRepository locations,
      SpecialHoursRepository specialHours,
      ApplicationEventPublisher events) {
    this.locations = locations;
    this.specialHours = specialHours;
    this.events = events;
  }

  /**
   * A page of the restaurant's locations, archived ones left out.
   *
   * @param pageable the page, already checked against the sort allow-list
   * @return the locations
   */
  @Transactional(readOnly = true)
  public Page<AdminLocation> list(Pageable pageable) {
    return locations.findAllBy(pageable).map(AdminLocation::of);
  }

  /**
   * One location.
   *
   * @param id the location id
   * @return the location
   * @throws DomainException with {@code NOT_FOUND} when there is none or it is archived
   */
  @Transactional(readOnly = true)
  public AdminLocation get(UUID id) {
    return AdminLocation.of(load(id));
  }

  /**
   * Opens a location: it takes orders once it has hours (BR-009).
   *
   * @param request the location's first details
   * @return the new location
   * @throws DomainException with {@code LOCATION_SLUG_TAKEN}, {@code INVALID_TIME_ZONE} or {@code
   *     INVALID_CURRENCY}
   */
  @Transactional
  @CacheEvict(
      cacheNames = {PublicLocationCache.LOCATIONS, PublicLocationCache.PAGES},
      allEntries = true)
  public AdminLocation create(NewLocation request) {
    Location location =
        new Location(
            request.slug(),
            request.name(),
            request.address(),
            request.phone(),
            zone(request.timeZone()),
            currency(request.currency()),
            request.orderPrefix());
    Location saved = save(location);
    audit("LOCATION_CREATED", saved.getId());
    return AdminLocation.of(saved);
  }

  /**
   * Replaces a location's editable details.
   *
   * @param id the location id
   * @param precondition the version the caller read
   * @param details the new details
   * @return the location after the change
   */
  @Transactional
  @CacheEvict(
      cacheNames = {PublicLocationCache.LOCATIONS, PublicLocationCache.PAGES},
      allEntries = true)
  public AdminLocation update(UUID id, IfMatch precondition, LocationDetails details) {
    Location location = load(id);
    precondition.check(location.getVersion());
    location.relocate(details.name(), details.address(), details.phone(), zone(details.timeZone()));
    location.describe(details.description(), details.email());
    location.changeOrderingRules(details.rules());
    location.changeSettings(details.settings());
    location.acceptOrders(details.acceptingOrders());
    location.changeLegalText(details.termsOfService(), details.privacyPolicy());
    Location saved = save(location);
    audit("LOCATION_UPDATED", id);
    return AdminLocation.of(saved);
  }

  /**
   * Replaces a location's weekly hours.
   *
   * @param id the location id
   * @param precondition the version the caller read
   * @param windows the new week; empty closes every day
   * @return the location after the change
   */
  @Transactional
  @CacheEvict(
      cacheNames = {PublicLocationCache.LOCATIONS, PublicLocationCache.PAGES},
      allEntries = true)
  public AdminLocation replaceWeeklyHours(
      UUID id, IfMatch precondition, List<OpeningWindow> windows) {
    Location location = load(id);
    precondition.check(location.getVersion());
    location.replaceWeeklyHours(windows);
    Location saved = save(location);
    audit("LOCATION_HOURS_CHANGED", id);
    return AdminLocation.of(saved);
  }

  /**
   * Sets the hours for one date, replacing any set before.
   *
   * @param id the location id
   * @param date the local date
   * @param window the window that day, or null to close all day
   * @param note why, for customers, or null
   */
  @Transactional
  @CacheEvict(
      cacheNames = {PublicLocationCache.LOCATIONS, PublicLocationCache.PAGES},
      allEntries = true)
  public void setSpecialHours(UUID id, LocalDate date, OpeningWindow window, String note) {
    load(id);
    removeSpecialHoursRow(id, date);
    specialHours.save(
        window == null
            ? SpecialHours.closed(id, date, note)
            : SpecialHours.open(id, date, window.opensAt(), window.closesAt(), note));
    audit("LOCATION_HOURS_CHANGED", id);
  }

  /**
   * Removes the hours for one date, so the weekly hours apply again.
   *
   * @param id the location id
   * @param date the local date
   */
  @Transactional
  @CacheEvict(
      cacheNames = {PublicLocationCache.LOCATIONS, PublicLocationCache.PAGES},
      allEntries = true)
  public void removeSpecialHours(UUID id, LocalDate date) {
    load(id);
    removeSpecialHoursRow(id, date);
    audit("LOCATION_HOURS_CHANGED", id);
  }

  /**
   * Archives a location. It leaves the storefront and every list, and its slug stays taken.
   *
   * @param id the location id
   * @param precondition the version the caller read
   */
  @Transactional
  @CacheEvict(
      cacheNames = {PublicLocationCache.LOCATIONS, PublicLocationCache.PAGES},
      allEntries = true)
  public void archive(UUID id, IfMatch precondition) {
    Location location = load(id);
    precondition.check(location.getVersion());
    locations.delete(location);
    audit("LOCATION_ARCHIVED", id);
  }

  private void removeSpecialHoursRow(UUID id, LocalDate date) {
    specialHours
        .findByLocationIdAndDateBetweenOrderByDate(id, date, date)
        .forEach(specialHours::delete);
    // The unique row for the date must be gone before the new one is inserted.
    specialHours.flush();
  }

  private Location load(UUID id) {
    return locations
        .findById(id)
        .orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No location %s".formatted(id)));
  }

  private Location save(Location location) {
    try {
      return locations.saveAndFlush(location);
    } catch (DataIntegrityViolationException e) {
      // The unique constraint is the check, so two requests for one slug cannot both win.
      if (String.valueOf(e.getMessage()).contains(SLUG_CONSTRAINT)) {
        throw new DomainException(
            LocationErrorCode.LOCATION_SLUG_TAKEN,
            "Slug %s is already used".formatted(location.getSlug()));
      }
      throw e;
    }
  }

  private void audit(String action, UUID id) {
    events.publishEvent(
        new AuditEvent(action, AuditEvent.Outcome.SUCCESS, null, TARGET, id.toString()));
  }

  private static ZoneId zone(String id) {
    try {
      return ZoneId.of(id);
    } catch (DateTimeException e) {
      throw new DomainException(
          LocationErrorCode.INVALID_TIME_ZONE, "Unknown time zone %s".formatted(id));
    }
  }

  private static Currency currency(String code) {
    try {
      Currency currency = Currency.getInstance(code);
      if (currency.getDefaultFractionDigits() < 0) {
        throw new IllegalArgumentException(code);
      }
      return currency;
    } catch (IllegalArgumentException e) {
      throw new DomainException(
          LocationErrorCode.INVALID_CURRENCY, "Unknown currency %s".formatted(code));
    }
  }
}

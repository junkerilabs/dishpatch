package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.ArchivedLocation;
import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.domain.SpecialHours;
import dev.manish.dishpatch.location.infrastructure.ArchivedLocations;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.location.infrastructure.SpecialHoursRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.ChangeSummary;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.context.ApplicationEventPublisher;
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
  private static final Duration MAX_CLOSURE = Duration.ofDays(7);

  private final LocationRepository locations;
  private final SpecialHoursRepository specialHours;
  private final ArchivedLocations archived;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param locations the location table
   * @param specialHours the special hours table
   * @param archived the archived locations, which JPA does not see
   * @param events publishes audit events
   * @param clock the source of the current time
   */
  public LocationManagement(
      LocationRepository locations,
      SpecialHoursRepository specialHours,
      ArchivedLocations archived,
      ApplicationEventPublisher events,
      Clock clock) {
    this.locations = locations;
    this.specialHours = specialHours;
    this.archived = archived;
    this.events = events;
    this.clock = clock;
  }

  /**
   * A page of the restaurant's locations, archived ones left out: every location for an owner, the
   * ones they work at for a staff member or manager (BR-007).
   *
   * @param staff the signed-in worker
   * @param pageable the page, already checked against the sort allow-list
   * @return the locations
   */
  @Transactional(readOnly = true)
  public Page<AdminLocation> list(StaffMember staff, Pageable pageable) {
    if (staff.everyLocation()) {
      return listAll(pageable);
    }
    if (staff.locationIds().isEmpty()) {
      return Page.empty(pageable);
    }
    return locations.findAllByIdIn(staff.locationIds(), pageable).map(AdminLocation::of);
  }

  /**
   * A page of every location of the bound tenant, for a platform operator.
   *
   * @param pageable the page, already checked against the sort allow-list
   * @return the locations
   */
  @Transactional(readOnly = true)
  public Page<AdminLocation> listAll(Pageable pageable) {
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
    audit("LOCATION_CREATED", saved);
    return AdminLocation.of(saved);
  }

  /**
   * Replaces a location's editable details.
   *
   * @param id the location id
   * @param precondition the version the caller read
   * @param details the new details
   * @param asOwner whether the caller may change what only owners do: the tax rate, the restaurant
   *     fee and the legal text (KAN-276). Without it those must be sent back as they are
   * @return the location after the change
   * @throws DomainException with {@code OWNERS_ONLY} when one of them differs without the right to
   *     change it
   */
  @Transactional
  @CacheEvict(
      cacheNames = {PublicLocationCache.LOCATIONS, PublicLocationCache.PAGES},
      allEntries = true)
  public AdminLocation update(
      UUID id, IfMatch precondition, LocationDetails details, boolean asOwner) {
    Location location = load(id);
    precondition.check(location.getVersion());
    if (!asOwner && changesOwnersPart(location, details)) {
      throw new DomainException(
          LocationScopeErrorCode.OWNERS_ONLY,
          "Only owners change the tax rate, the restaurant fee, the terms and the privacy policy");
    }
    String name = location.getName();
    OrderingRules rules = location.getOrderingRules();
    location.relocate(details.name(), details.address(), details.phone(), zone(details.timeZone()));
    location.describe(details.description(), details.email());
    location.changeOrderingRules(details.rules());
    location.changeSettings(details.settings());
    location.acceptOrders(details.acceptingOrders());
    if (details.autoAcceptOrders() != null) {
      location.acceptOrdersAutomatically(details.autoAcceptOrders());
    }
    if (details.cateringInquiries() != null) {
      location.takeCateringInquiries(details.cateringInquiries());
    }
    location.changeLegalText(details.termsOfService(), details.privacyPolicy());
    Location saved = save(location);
    OrderingRules now = saved.getOrderingRules();
    audit(
        "LOCATION_UPDATED",
        id,
        "%s. %s"
            .formatted(
                saved.getName(),
                new ChangeSummary()
                    .add("Name", name, saved.getName())
                    .add("Tax rate", rules.taxRate(), now.taxRate())
                    .add("Restaurant fee", rules.restaurantFee(), now.restaurantFee())
                    .add("Delivery fee", rules.deliveryFee(), now.deliveryFee())
                    .add("Minimum order", rules.minOrderAmount(), now.minOrderAmount())
                    .add("Pickup", rules.acceptsPickup(), now.acceptsPickup())
                    .add("Delivery", rules.acceptsDelivery(), now.acceptsDelivery())
                    .text()));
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
    audit("LOCATION_HOURS_CHANGED", saved);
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
    Location location = load(id);
    removeSpecialHoursRow(id, date);
    specialHours.save(
        window == null
            ? SpecialHours.closed(id, date, note)
            : SpecialHours.open(id, date, window.opensAt(), window.closesAt(), note));
    audit("LOCATION_HOURS_CHANGED", location);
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
    Location location = load(id);
    removeSpecialHoursRow(id, date);
    audit("LOCATION_HOURS_CHANGED", location);
  }

  /**
   * Changes how much staff may take off an order without a manager (KAN-376).
   *
   * @param id the location id
   * @param percent the percent of the food and drink, from 0 to 100
   * @return the location after the change
   */
  @Transactional
  public AdminLocation limitStaffDiscounts(UUID id, BigDecimal percent) {
    Location location = load(id);
    location.limitStaffDiscounts(percent);
    Location saved = save(location);
    audit("STAFF_DISCOUNT_LIMIT_CHANGED", saved);
    return AdminLocation.of(saved);
  }

  /**
   * Changes whether staff need a manager to take a dish off once the kitchen has it (KAN-508).
   *
   * @param id the location id
   * @param needed true when they do
   * @return whether they do after the change
   */
  @Transactional
  public boolean askManagerToTakeOff(UUID id, boolean needed) {
    Location location = load(id);
    location.askManagerToTakeOff(needed);
    Location saved = save(location);
    audit("TAKE_OFF_APPROVAL_CHANGED", saved);
    return saved.isTakingOffNeedsManager();
  }

  /**
   * Says whether staff need a manager to take a dish off once the kitchen has it.
   *
   * @param id the location id
   * @return true when they do
   */
  @Transactional(readOnly = true)
  public boolean asksManagerToTakeOff(UUID id) {
    return load(id).isTakingOffNeedsManager();
  }

  /**
   * Closes a location early: until a given time, or for the rest of its own day. It reopens by
   * itself when the time comes, with no job to reset it (KAN-81).
   *
   * @param id the location id
   * @param until when the closure ends, or null for the end of the location's day
   * @return the location after the change
   * @throws DomainException with {@code INVALID_CLOSURE} when the time is not in the next week
   */
  @Transactional
  @CacheEvict(
      cacheNames = {PublicLocationCache.LOCATIONS, PublicLocationCache.PAGES},
      allEntries = true)
  public AdminLocation closeEarly(UUID id, Instant until) {
    Location location = load(id);
    if (until == null) {
      location.closeForTheRestOfTheDay(clock.instant());
    } else {
      closeUntil(location, until);
    }
    Location saved = save(location);
    audit("LOCATION_CLOSED_EARLY", saved);
    return AdminLocation.of(saved);
  }

  /**
   * Ends an early closure now.
   *
   * @param id the location id
   * @return the location after the change
   */
  @Transactional
  @CacheEvict(
      cacheNames = {PublicLocationCache.LOCATIONS, PublicLocationCache.PAGES},
      allEntries = true)
  public AdminLocation reopen(UUID id) {
    Location location = load(id);
    location.reopen();
    Location saved = save(location);
    audit("LOCATION_REOPENED", saved);
    return AdminLocation.of(saved);
  }

  /**
   * Saves where a location is, found by geocoding its address.
   *
   * @param id the location id
   * @param geocodedAddress the address that was looked up
   * @param at where it is
   * @return the location after the change
   * @throws DomainException with {@code STALE_VERSION} when the address changed during the lookup
   */
  @Transactional
  @CacheEvict(
      cacheNames = {PublicLocationCache.LOCATIONS, PublicLocationCache.PAGES},
      allEntries = true)
  public AdminLocation placeAt(UUID id, PostalAddress geocodedAddress, Coordinates at) {
    Location location = load(id);
    if (!location.getAddress().equals(geocodedAddress)) {
      throw new DomainException(
          PlatformErrorCode.STALE_VERSION, "The address changed while it was looked up");
    }
    location.locateAt(at.latitude(), at.longitude());
    Location saved = save(location);
    audit("LOCATION_GEOCODED", location);
    return AdminLocation.of(saved);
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
    audit("LOCATION_ARCHIVED", location);
  }

  /**
   * A page of the restaurant's archived locations, most recently archived first.
   *
   * @param pageable the page
   * @return the archived locations
   */
  @Transactional(readOnly = true)
  public Page<ArchivedLocation> listArchived(Pageable pageable) {
    return archived.list(pageable);
  }

  /**
   * Brings an archived location back with its details, hours and zones. Its slug stayed taken, so
   * links to it work again.
   *
   * @param id the location id
   * @return the location after the change
   * @throws DomainException with {@code NOT_FOUND} when there is no archived location with that id
   */
  @Transactional
  @CacheEvict(
      cacheNames = {PublicLocationCache.LOCATIONS, PublicLocationCache.PAGES},
      allEntries = true)
  public AdminLocation restore(UUID id) {
    if (!archived.restore(id)) {
      throw new DomainException(
          PlatformErrorCode.NOT_FOUND, "No archived location %s".formatted(id));
    }
    Location restored = load(id);
    audit("LOCATION_RESTORED", restored);
    return AdminLocation.of(restored);
  }

  /** Whether the new details change what customers are charged by law or agree to. */
  private static boolean changesOwnersPart(Location location, LocationDetails details) {
    OrderingRules rules = location.getOrderingRules();
    return rules.taxRate().compareTo(details.rules().taxRate()) != 0
        || rules.restaurantFee().compareTo(details.rules().restaurantFee()) != 0
        || !location.getTermsOfService().equals(Optional.ofNullable(details.termsOfService()))
        || !location.getPrivacyPolicy().equals(Optional.ofNullable(details.privacyPolicy()));
  }

  private void removeSpecialHoursRow(UUID id, LocalDate date) {
    specialHours
        .findByLocationIdAndDateBetweenOrderByDate(id, date, date)
        .forEach(specialHours::delete);
    // The unique row for the date must be gone before the new one is inserted.
    specialHours.flush();
  }

  /**
   * Whether staff stopped a location's online orders, for its tills (KAN-497).
   *
   * @param id the location
   * @return the pause, or that there is none
   */
  @Transactional(readOnly = true)
  public OnlineOrders onlineOrders(UUID id) {
    return OnlineOrders.of(load(id), clock.instant());
  }

  /**
   * Stops a location's online orders, as closing it early does, or until staff start them again.
   *
   * @param id the location
   * @param until when they start again by themselves, at most a week ahead, or empty for when staff
   *     start them
   * @return the pause
   * @throws DomainException with {@link LocationErrorCode#INVALID_CLOSURE} when it ends in the past
   *     or more than a week ahead
   */
  @Transactional
  @CacheEvict(
      cacheNames = {PublicLocationCache.LOCATIONS, PublicLocationCache.PAGES},
      allEntries = true)
  public OnlineOrders pauseOnlineOrders(UUID id, Optional<Instant> until) {
    Location location = load(id);
    location.acceptOrders(until.isPresent());
    until.ifPresent(end -> closeUntil(location, end));
    Location saved = save(location);
    audit("ONLINE_ORDERS_PAUSED", saved);
    return OnlineOrders.of(saved, clock.instant());
  }

  /**
   * Starts a location's online orders again, whichever way they were stopped.
   *
   * @param id the location
   * @return that there is no pause
   */
  @Transactional
  @CacheEvict(
      cacheNames = {PublicLocationCache.LOCATIONS, PublicLocationCache.PAGES},
      allEntries = true)
  public OnlineOrders resumeOnlineOrders(UUID id) {
    Location location = load(id);
    location.acceptOrders(true);
    location.reopen();
    Location saved = save(location);
    audit("LOCATION_REOPENED", saved);
    return OnlineOrders.of(saved, clock.instant());
  }

  private void closeUntil(Location location, Instant until) {
    Instant now = clock.instant();
    if (!until.isAfter(now) || until.isAfter(now.plus(MAX_CLOSURE))) {
      throw new DomainException(
          LocationErrorCode.INVALID_CLOSURE, "A closure must end after now and within a week");
    }
    location.closeUntil(until);
  }

  private Location load(UUID id) {
    return locations
        .findById(id)
        .orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No location %s".formatted(id)));
  }

  private Location save(Location location) {
    return UniqueConstraints.save(
        () -> locations.saveAndFlush(location),
        SLUG_CONSTRAINT,
        () ->
            new DomainException(
                LocationErrorCode.LOCATION_SLUG_TAKEN,
                "Slug %s is already used".formatted(location.getSlug())));
  }

  private void audit(String action, Location location) {
    audit(action, location.getId(), location.getName());
  }

  private void audit(String action, UUID id, String detail) {
    events.publishEvent(
        new AuditEvent(action, AuditEvent.Outcome.SUCCESS, null, TARGET, id.toString())
            .withDetail(detail));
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
      // Prices, fees and every money column keep two decimals, so a currency without cents, such as
      // JPY, or with three decimals, such as KWD, would be charged wrongly (KAN-279).
      if (currency.getDefaultFractionDigits() != 2) {
        throw new IllegalArgumentException(code);
      }
      return currency;
    } catch (IllegalArgumentException e) {
      throw new DomainException(
          LocationErrorCode.INVALID_CURRENCY,
          "%s is not a currency with two decimals, such as USD".formatted(code));
    }
  }
}

package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.BusinessHours;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.SpecialHours;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.location.infrastructure.SpecialHoursRepository;
import dev.manish.dishpatch.shared.cache.TenantKeyGenerator;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;

/**
 * Loads the storefront's copies of the tenant's locations and caches them per tenant. Changes to a
 * location evict both caches; the expiry in {@code spring.cache.caffeine.spec} is the safety net.
 * Each read runs a fixed number of queries: the locations, their hours in one batch, and their
 * special hours in one query.
 */
public class PublicLocationCache {

  /** The cache of single locations, by tenant and id. */
  public static final String LOCATIONS = "public-locations";

  /** The cache of location pages, by tenant and page request. */
  public static final String PAGES = "public-location-pages";

  private final LocationRepository locations;
  private final SpecialHoursRepository specialHours;
  private final Clock clock;

  /**
   * Creates the cache.
   *
   * @param locations the location table
   * @param specialHours the special hours table
   * @param clock the source of today's date
   */
  public PublicLocationCache(
      LocationRepository locations, SpecialHoursRepository specialHours, Clock clock) {
    this.locations = locations;
    this.specialHours = specialHours;
    this.clock = clock;
  }

  /**
   * A location of the bound tenant.
   *
   * @param id the location id
   * @return the copy
   * @throws DomainException with {@code NOT_FOUND} when there is none or it is archived
   */
  @Cacheable(cacheNames = LOCATIONS, keyGenerator = TenantKeyGenerator.NAME)
  @Transactional(readOnly = true)
  public PublicLocation get(UUID id) {
    Location location =
        locations
            .findById(id)
            .orElseThrow(() ->
                new DomainException(PlatformErrorCode.NOT_FOUND, "No location %s".formatted(id)));
    return PublicLocation.of(location, special(List.of(id)).getOrDefault(id, List.of()));
  }

  /**
   * A page of the bound tenant's locations.
   *
   * @param pageable the page, already checked against the sort allow-list
   * @return the copies
   */
  @Cacheable(cacheNames = PAGES, keyGenerator = TenantKeyGenerator.NAME)
  @Transactional(readOnly = true)
  public Page<PublicLocation> list(Pageable pageable) {
    Page<Location> page = locations.findAllBy(pageable);
    Map<UUID, List<SpecialHours>> special =
        special(page.getContent().stream().map(Location::getId).toList());
    List<PublicLocation> content =
        page.getContent().stream()
            .map(location ->
                PublicLocation.of(location, special.getOrDefault(location.getId(), List.of())))
            .toList();
    return new PageImpl<>(content, pageable, page.getTotalElements());
  }

  /**
   * The special hours of some locations from yesterday to the day after the lookahead, as seen from
   * any time zone: a day either side of today in UTC covers every zone's today.
   */
  private Map<UUID, List<SpecialHours>> special(List<UUID> locationIds) {
    if (locationIds.isEmpty()) {
      return Map.of();
    }
    LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
    return specialHours
        .findByLocationIdInAndDateBetweenOrderByDate(
            locationIds, today.minusDays(2), today.plusDays(BusinessHours.LOOKAHEAD_DAYS + 2))
        .stream()
        .collect(Collectors.groupingBy(SpecialHours::getLocationId));
  }
}

package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.LocationCategory;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.infrastructure.LocationCategoryRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.ChangeSummary;
import dev.manish.dishpatch.shared.web.IfMatch;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

/**
 * Platform operators keep the categories that classify locations (KAN-160). The public list is
 * cached; every change evicts it. Each change goes to the platform audit log.
 */
public class LocationCategories {

  /** The cache holding the public list. */
  public static final String CACHE = "location-categories";

  private static final String NAME_CONSTRAINT = "uq_location_categories_name";
  private static final String TARGET = "location_category";

  private final LocationCategoryRepository categories;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param categories the category table
   * @param events where audit events are published
   * @param clock when a category was archived
   */
  public LocationCategories(
      LocationCategoryRepository categories, ApplicationEventPublisher events, Clock clock) {
    this.categories = categories;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Every category, archived ones included, for operators.
   *
   * @return the categories in list order
   */
  @Transactional(readOnly = true)
  public List<LocationCategory> list() {
    return categories.findAllByOrderByPositionAscNameAsc();
  }

  /**
   * The categories in use, for anyone.
   *
   * @return the names and ids in list order
   */
  @Transactional(readOnly = true)
  @Cacheable(CACHE)
  public List<PublicCategory> listInUse() {
    return categories.findByArchivedAtIsNullOrderByPositionAscNameAsc().stream()
        .map(category -> new PublicCategory(category.getId(), category.getName()))
        .toList();
  }

  /**
   * Adds a category at the end of the list.
   *
   * @param name its name
   * @return the new category
   * @throws DomainException with {@code LOCATION_CATEGORY_NAME_TAKEN} or {@code
   *     LOCATION_CATEGORY_LIMIT_REACHED}
   */
  @Transactional
  @CacheEvict(cacheNames = CACHE, allEntries = true)
  public LocationCategory create(String name) {
    int count = categories.findAllForChangeByOrderByPositionAscNameAsc().size();
    if (count >= LocationCategory.MAX_CATEGORIES) {
      throw new DomainException(
          LocationErrorCode.LOCATION_CATEGORY_LIMIT_REACHED,
          "The platform may have %d categories".formatted(LocationCategory.MAX_CATEGORIES));
    }
    LocationCategory saved = save(new LocationCategory(name, count));
    audit("LOCATION_CATEGORY_CREATED", saved, saved.getName());
    return saved;
  }

  /**
   * Renames a category.
   *
   * @param id the category
   * @param precondition the version the operator read
   * @param name the new name
   * @return the category after the change
   */
  @Transactional
  @CacheEvict(cacheNames = CACHE, allEntries = true)
  public LocationCategory rename(UUID id, IfMatch precondition, String name) {
    LocationCategory category = load(id);
    precondition.check(category.getVersion());
    String before = category.getName();
    category.rename(name);
    LocationCategory saved = save(category);
    audit(
        "LOCATION_CATEGORY_RENAMED",
        saved,
        new ChangeSummary().add("Name", before, saved.getName()).text());
    return saved;
  }

  /**
   * Puts the categories in use in a new order. Archived categories move after them, keeping their
   * order among themselves.
   *
   * @param ids every category in use, each once, in the new order
   * @return every category in the new order
   * @throws DomainException with {@code LOCATION_CATEGORY_ORDER_INVALID} unless the ids are exactly
   *     the categories in use
   */
  @Transactional
  @CacheEvict(cacheNames = CACHE, allEntries = true)
  public List<LocationCategory> reorder(List<UUID> ids) {
    List<LocationCategory> all = categories.findAllForChangeByOrderByPositionAscNameAsc();
    Map<UUID, LocationCategory> inUse =
        categories.findByArchivedAtIsNullOrderByPositionAscNameAsc().stream()
            .collect(Collectors.toMap(LocationCategory::getId, Function.identity()));
    if (ids.size() != inUse.size() || !inUse.keySet().equals(new HashSet<>(ids))) {
      throw new DomainException(
          LocationErrorCode.LOCATION_CATEGORY_ORDER_INVALID,
          "List every category in use exactly once");
    }
    for (int position = 0; position < ids.size(); position++) {
      inUse.get(ids.get(position)).moveTo(position);
    }
    int next = ids.size();
    for (LocationCategory category : all) {
      if (category.getArchivedAt().isPresent()) {
        category.moveTo(next++);
      }
    }
    events.publishEvent(
        new AuditEvent(
            "LOCATION_CATEGORIES_REORDERED", AuditEvent.Outcome.SUCCESS, null, TARGET, null));
    return list();
  }

  /**
   * Archives a category: it leaves the public list and cannot be assigned again, and locations
   * already in it stay in it.
   *
   * @param id the category
   * @param precondition the version the operator read
   * @return the category after the change
   */
  @Transactional
  @CacheEvict(cacheNames = CACHE, allEntries = true)
  public LocationCategory archive(UUID id, IfMatch precondition) {
    LocationCategory category = load(id);
    precondition.check(category.getVersion());
    category.archive(clock.instant());
    LocationCategory saved = categories.saveAndFlush(category);
    audit("LOCATION_CATEGORY_ARCHIVED", saved, saved.getName());
    return saved;
  }

  private LocationCategory load(UUID id) {
    return categories
        .findById(id)
        .orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No category %s".formatted(id)));
  }

  private LocationCategory save(LocationCategory category) {
    return UniqueConstraints.save(
        () -> categories.saveAndFlush(category),
        NAME_CONSTRAINT,
        () ->
            new DomainException(
                LocationErrorCode.LOCATION_CATEGORY_NAME_TAKEN,
                "A category is already named %s".formatted(category.getName())));
  }

  private void audit(String action, LocationCategory category, String detail) {
    events.publishEvent(
        new AuditEvent(
                action, AuditEvent.Outcome.SUCCESS, null, TARGET, category.getId().toString())
            .withDetail(detail));
  }

  /**
   * A category as anyone sees it.
   *
   * @param id the category id
   * @param name its name
   */
  @Schema(name = "PublicLocationCategory")
  public record PublicCategory(UUID id, String name) {}
}

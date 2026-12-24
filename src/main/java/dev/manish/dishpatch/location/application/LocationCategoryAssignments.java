package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.LocationCategory;
import dev.manish.dishpatch.location.domain.LocationCategoryAssignment;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.infrastructure.LocationCategoryAssignmentRepository;
import dev.manish.dishpatch.location.infrastructure.LocationCategoryRepository;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

/** Which categories the current tenant's locations are in (KAN-160). */
public class LocationCategoryAssignments {

  private final LocationRepository locations;
  private final LocationCategoryRepository categories;
  private final LocationCategoryAssignmentRepository assignments;
  private final ApplicationEventPublisher events;

  /**
   * Creates the use cases.
   *
   * @param locations the location table
   * @param categories the category table
   * @param assignments the assignment table
   * @param events where audit events are published
   */
  public LocationCategoryAssignments(
      LocationRepository locations,
      LocationCategoryRepository categories,
      LocationCategoryAssignmentRepository assignments,
      ApplicationEventPublisher events) {
    this.locations = locations;
    this.categories = categories;
    this.assignments = assignments;
    this.events = events;
  }

  /**
   * The categories a location is in.
   *
   * @param locationId the location
   * @return its categories in list order, archived ones included
   * @throws DomainException with {@code NOT_FOUND} when the tenant has no such location
   */
  @Transactional(readOnly = true)
  public List<LocationCategory> categoriesOf(UUID locationId) {
    requireLocation(locationId);
    return sorted(
        categories.findByIdIn(
            assignments.findByLocationId(locationId).stream()
                .map(LocationCategoryAssignment::getCategoryId)
                .toList()));
  }

  /**
   * Replaces the categories a location is in. A category already assigned may stay after it is
   * archived; a new one must be in use.
   *
   * @param locationId the location
   * @param categoryIds every category it should be in
   * @return its categories in list order
   * @throws DomainException with {@code NOT_FOUND} when the tenant has no such location, or {@code
   *     LOCATION_CATEGORIES_INVALID} for an unknown or archived category, or too many
   */
  @Transactional
  public List<LocationCategory> assign(UUID locationId, Set<UUID> categoryIds) {
    requireLocation(locationId);
    if (categoryIds.size() > LocationCategory.MAX_PER_LOCATION) {
      throw new DomainException(
          LocationErrorCode.LOCATION_CATEGORIES_INVALID,
          "A location may be in %d categories".formatted(LocationCategory.MAX_PER_LOCATION));
    }
    List<LocationCategoryAssignment> current = assignments.findByLocationId(locationId);
    Set<UUID> kept =
        current.stream()
            .map(LocationCategoryAssignment::getCategoryId)
            .filter(categoryIds::contains)
            .collect(Collectors.toSet());
    List<LocationCategory> wanted = categories.findByIdIn(categoryIds);
    boolean allUsable =
        wanted.size() == categoryIds.size()
            && wanted.stream()
                .allMatch(category ->
                    category.getArchivedAt().isEmpty() || kept.contains(category.getId()));
    if (!allUsable) {
      throw new DomainException(
          LocationErrorCode.LOCATION_CATEGORIES_INVALID,
          "Every new category must exist and be in use");
    }
    current.stream()
        .filter(assignment -> !kept.contains(assignment.getCategoryId()))
        .forEach(assignments::delete);
    assignments.flush();
    categoryIds.stream()
        .filter(id -> !kept.contains(id))
        .forEach(id -> assignments.save(new LocationCategoryAssignment(locationId, id)));
    events.publishEvent(
        new AuditEvent(
                "LOCATION_CATEGORIES_CHANGED",
                AuditEvent.Outcome.SUCCESS,
                null,
                "location",
                locationId.toString())
            .withDetail(
                wanted.isEmpty()
                    ? "Now in none"
                    : "Now in %s"
                        .formatted(
                            wanted.stream()
                                .map(LocationCategory::getName)
                                .sorted()
                                .collect(Collectors.joining(", ")))));
    return sorted(wanted);
  }

  private void requireLocation(UUID locationId) {
    if (locations.findById(locationId).isEmpty()) {
      throw new DomainException(
          PlatformErrorCode.NOT_FOUND, "No location %s".formatted(locationId));
    }
  }

  private static List<LocationCategory> sorted(List<LocationCategory> categories) {
    return categories.stream()
        .sorted(
            Comparator.comparingInt(LocationCategory::getPosition)
                .thenComparing(LocationCategory::getName))
        .toList();
  }
}

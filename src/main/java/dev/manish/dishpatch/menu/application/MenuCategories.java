package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.menu.MenuChanged;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuRevisions;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Managers organize menu categories (KAN-87). A category belongs to one location, or to the whole
 * brand when it has none (BR-010). Owners change any category; managers change only their own
 * locations' and may read the brand-wide ones (BR-007). Every change raises the menu revision and
 * publishes {@link MenuChanged} in the same transaction.
 */
@Service
public class MenuCategories {

  private static final String LOCATION_EXISTS =
      "SELECT EXISTS (SELECT 1 FROM locations WHERE tenant_id = :tenantId AND id = :id)";

  private final MenuCategoryRepository categories;
  private final MenuRevisions revisions;
  private final TenantJdbc jdbc;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param categories reads and saves categories
   * @param revisions raises the menu revision
   * @param jdbc checks that a location exists, since this module reads no location tables
   * @param events publishes {@link MenuChanged}
   * @param clock the time an archive is stamped with
   */
  MenuCategories(
      MenuCategoryRepository categories,
      MenuRevisions revisions,
      TenantJdbc jdbc,
      ApplicationEventPublisher events,
      Clock clock) {
    this.categories = categories;
    this.revisions = revisions;
    this.jdbc = jdbc;
    this.events = events;
    this.clock = clock;
  }

  /**
   * The categories of one location's own menu or of the brand-wide menu, active ones by position
   * and then archived ones by name.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location, or empty for the brand-wide menu
   * @return the categories
   * @throws DomainException with {@link LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} for a manager
   *     reading another location, or {@link PlatformErrorCode#NOT_FOUND} for an unknown location
   */
  @Transactional(readOnly = true)
  public List<MenuCategory> list(StaffMember staff, Optional<UUID> locationId) {
    locationId.ifPresent(location -> requireLocation(staff, location));
    return inScope(locationId.orElse(null));
  }

  /**
   * Adds a category at the end of its menu.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location, or {@code null} for the brand-wide menu, which only owners
   *     change
   * @param name the name customers read
   * @param description the text under it, possibly empty
   * @return the new category
   */
  @Transactional
  public MenuCategory create(StaffMember staff, UUID locationId, String name, String description) {
    MenuCategory category;
    if (locationId == null) {
      staff.requireEveryLocation();
      lockMenu(null);
      category = MenuCategory.brandWide(name, description, nextPosition(null));
    } else {
      requireLocation(staff, locationId);
      lockMenu(locationId);
      category = MenuCategory.forLocation(locationId, name, description, nextPosition(locationId));
    }
    MenuCategory saved = categories.saveAndFlush(category);
    changed(locationId);
    return saved;
  }

  /**
   * Renames a category or changes its description.
   *
   * @param staff the signed-in owner or manager
   * @param categoryId the category
   * @param precondition the version the caller last read
   * @param name the new name, or empty to keep it
   * @param description the new description, or empty to keep it; an empty string removes it
   * @return the changed category
   */
  @Transactional
  public MenuCategory update(
      StaffMember staff,
      UUID categoryId,
      IfMatch precondition,
      Optional<String> name,
      Optional<String> description) {
    MenuCategory category = editable(staff, categoryId, precondition);
    lockMenu(category.getLocationId().orElse(null));
    category.rename(
        name.orElse(category.getName()),
        description.orElseGet(() -> category.getDescription().orElse("")));
    return save(category);
  }

  /**
   * Archives a category, so it leaves the menu but past orders still name it. The others close the
   * gap. Archiving an archived category changes nothing.
   *
   * @param staff the signed-in owner or manager
   * @param categoryId the category
   * @param precondition the version the caller last read
   * @return the archived category
   */
  @Transactional
  public MenuCategory archive(StaffMember staff, UUID categoryId, IfMatch precondition) {
    MenuCategory category = editable(staff, categoryId, precondition);
    if (category.isArchived()) {
      return category;
    }
    UUID locationId = category.getLocationId().orElse(null);
    lockMenu(locationId);
    category.archive(clock.instant());
    categories.flush();
    renumber(inScope(locationId).stream().filter(c -> !c.isArchived()).toList());
    return save(category);
  }

  /**
   * Brings an archived category back at the end of its menu. Restoring an active category changes
   * nothing.
   *
   * @param staff the signed-in owner or manager
   * @param categoryId the category
   * @param precondition the version the caller last read
   * @return the restored category
   */
  @Transactional
  public MenuCategory restore(StaffMember staff, UUID categoryId, IfMatch precondition) {
    MenuCategory category = editable(staff, categoryId, precondition);
    if (!category.isArchived()) {
      return category;
    }
    UUID locationId = category.getLocationId().orElse(null);
    lockMenu(locationId);
    category.restore(nextPosition(locationId));
    return save(category);
  }

  /**
   * Puts a menu's active categories in a new order, all in one transaction.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location, or {@code null} for the brand-wide menu
   * @param categoryIds every active category of that menu, once each, in the new order
   * @throws DomainException with {@link MenuErrorCode#CATEGORY_ORDER_MISMATCH} when the list is not
   *     exactly the menu's active categories
   */
  @Transactional
  public void reorder(StaffMember staff, UUID locationId, List<UUID> categoryIds) {
    if (locationId == null) {
      staff.requireEveryLocation();
    } else {
      requireLocation(staff, locationId);
    }
    lockMenu(locationId);
    List<MenuCategory> active = inScope(locationId).stream().filter(c -> !c.isArchived()).toList();
    List<UUID> activeIds = active.stream().map(MenuCategory::getId).toList();
    if (categoryIds.size() != activeIds.size()
        || !new HashSet<>(categoryIds).equals(new HashSet<>(activeIds))) {
      throw new DomainException(
          MenuErrorCode.CATEGORY_ORDER_MISMATCH,
          "List each active category once; the menu may have changed since you read it");
    }
    renumber(
        categoryIds.stream()
            .map(id -> active.stream().filter(c -> c.getId().equals(id)).findFirst().orElseThrow())
            .toList());
    changed(locationId);
  }

  /**
   * Gives categories the positions 0, 1, 2 and so on in the order given, changing only those that
   * moved, then writes the changes so the deferred unique position constraint is checked now.
   *
   * @param inOrder the active categories of one menu, in their new order
   */
  private void renumber(List<MenuCategory> inOrder) {
    for (int position = 0; position < inOrder.size(); position++) {
      MenuCategory category = inOrder.get(position);
      if (category.getSortOrder().orElse(-1) != position) {
        category.moveTo(position);
      }
    }
    categories.flush();
  }

  /**
   * Finds a category the caller may change at the version they last read.
   *
   * @param staff the caller
   * @param categoryId the category
   * @param precondition the version from the caller's {@code If-Match}
   * @return the category
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     category, or a scope or version refusal
   */
  private MenuCategory editable(StaffMember staff, UUID categoryId, IfMatch precondition) {
    MenuCategory category =
        categories
            .findById(categoryId)
            .orElseThrow(
                () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such category"));
    category
        .getLocationId()
        .ifPresentOrElse(
            location -> staff.requireWorksAt(location), () -> staff.requireEveryLocation());
    precondition.check(category.getVersion());
    return category;
  }

  /**
   * Raises a menu's revision before its categories are read or changed. The counter row stays
   * locked until the transaction ends, so changes to the same menu run one after another: two new
   * categories never get the same position, and a reorder never works from an outdated list.
   *
   * @param locationId the location whose own menu changes, or {@code null} for the brand-wide menu
   */
  private void lockMenu(UUID locationId) {
    revisions.raise(locationId);
  }

  /**
   * Saves a category and publishes the change of its menu.
   *
   * @param category the new or changed category
   * @return the saved category
   */
  private MenuCategory save(MenuCategory category) {
    MenuCategory saved = categories.saveAndFlush(category);
    changed(category.getLocationId().orElse(null));
    return saved;
  }

  /**
   * Publishes {@link MenuChanged} inside the current transaction. The menu's revision was already
   * raised by {@link #lockMenu}.
   *
   * @param locationId the location whose own menu changed, or {@code null} for the brand-wide menu
   */
  private void changed(UUID locationId) {
    events.publishEvent(MenuChanged.at(locationId));
  }

  /**
   * The categories of one menu, archived ones included.
   *
   * @param locationId the location, or {@code null} for the brand-wide menu
   * @return active categories by position, then archived ones by name
   */
  private List<MenuCategory> inScope(UUID locationId) {
    return locationId == null
        ? categories.findByLocationIdIsNullOrderBySortOrderAscNameAsc()
        : categories.findByLocationIdOrderBySortOrderAscNameAsc(locationId);
  }

  /**
   * The position after the last active category of a menu.
   *
   * @param locationId the location, or {@code null} for the brand-wide menu
   * @return the number of active categories
   */
  private int nextPosition(UUID locationId) {
    return (int) inScope(locationId).stream().filter(c -> !c.isArchived()).count();
  }

  /**
   * Refuses a location the caller doesn't work at or the tenant doesn't have.
   *
   * @param staff the caller
   * @param locationId the location
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when the tenant has no such
   *     location, or a scope refusal
   */
  private void requireLocation(StaffMember staff, UUID locationId) {
    staff.requireWorksAt(locationId);
    boolean exists =
        Boolean.TRUE.equals(
            jdbc.sql(LOCATION_EXISTS).param("id", locationId).query(Boolean.class).single());
    if (!exists) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "No such location");
    }
  }
}

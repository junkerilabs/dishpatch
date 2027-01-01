package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.menu.KitchenMark;
import dev.manish.dishpatch.menu.MenuChanged;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.OfferedFor;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;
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

  private final MenuCategoryRepository categories;
  private final MenuAccess access;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param categories reads and saves categories
   * @param access checks who may change what, and records each change
   * @param clock the time an archive is stamped with
   */
  MenuCategories(MenuCategoryRepository categories, MenuAccess access, Clock clock) {
    this.categories = categories;
    this.access = access;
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
    locationId.ifPresent(location -> access.requireLocation(staff, location));
    return inScope(locationId.orElse(null));
  }

  /**
   * Adds a category whose dishes show like any other on the kitchen's tickets.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location, or {@code null} for the brand-wide menu
   * @param name the name customers read
   * @param description the text under it, possibly empty
   * @return the new category
   */
  @Transactional
  public MenuCategory create(StaffMember staff, UUID locationId, String name, String description) {
    return create(staff, locationId, name, description, KitchenMark.NONE);
  }

  /**
   * Adds a category at the end of its menu.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location, or {@code null} for the brand-wide menu, which only owners
   *     change
   * @param name the name customers read
   * @param description the text under it, possibly empty
   * @param mark how its dishes show on the kitchen's tickets
   * @return the new category
   */
  @Transactional
  public MenuCategory create(
      StaffMember staff, UUID locationId, String name, String description, KitchenMark mark) {
    access.requireEditor(staff, locationId);
    access.lock(locationId);
    MenuLimits.requireCategoryRoom(activeCount(locationId));
    MenuCategory category =
        locationId == null
            ? MenuCategory.brandWide(name, description, nextPosition(null))
            : MenuCategory.forLocation(locationId, name, description, nextPosition(locationId));
    category.markForKitchen(mark);
    MenuCategory saved = categories.saveAndFlush(category);
    access.changed(locationId);
    return saved;
  }

  /**
   * Renames a category, or changes its description or how its dishes show on the kitchen's tickets.
   *
   * @param staff the signed-in owner or manager
   * @param categoryId the category
   * @param precondition the version the caller last read
   * @param name the new name, or empty to keep it
   * @param description the new description, or empty to keep it; an empty string removes it
   * @param mark changes how its dishes show on the kitchen's tickets
   * @return the changed category
   */
  @Transactional
  public MenuCategory update(
      StaffMember staff,
      UUID categoryId,
      IfMatch precondition,
      Optional<String> name,
      Optional<String> description,
      UnaryOperator<KitchenMark> mark) {
    MenuCategory category = editable(staff, categoryId, precondition);
    access.lock(category.getLocationId().orElse(null));
    category.rename(
        name.orElse(category.getName()),
        description.orElseGet(() -> category.getDescription().orElse("")));
    category.markForKitchen(mark.apply(category.getKitchenMark()));
    return save(category);
  }

  /**
   * Chooses whether a category's items are for everyday orders, catering or both (KAN-302). An item
   * that chose for itself keeps its choice.
   *
   * @param staff the signed-in owner or manager
   * @param categoryId the category
   * @param precondition the version the caller last read
   * @param offeredFor the menus
   * @return the changed category
   */
  @Transactional
  public MenuCategory offerFor(
      StaffMember staff, UUID categoryId, IfMatch precondition, OfferedFor offeredFor) {
    MenuCategory category = editable(staff, categoryId, precondition);
    access.lock(category.getLocationId().orElse(null));
    category.offerFor(offeredFor);
    access.auditCatering(staff, "menu_category", categoryId);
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
    access.lock(locationId);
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
    access.lock(locationId);
    MenuLimits.requireCategoryRoom(activeCount(locationId));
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
    access.requireEditor(staff, locationId);
    access.lock(locationId);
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
    access.changed(locationId);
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
        categories.findById(categoryId).orElseThrow(() -> MenuAccess.notFound("No such category"));
    access.requireEditorOf(staff, category.getLocationId().orElse(null));
    precondition.check(category.getVersion());
    return category;
  }

  /**
   * Saves a category and publishes the change of its menu.
   *
   * @param category the new or changed category
   * @return the saved category
   */
  private MenuCategory save(MenuCategory category) {
    MenuCategory saved = categories.saveAndFlush(category);
    access.changed(category.getLocationId().orElse(null));
    return saved;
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

  private long activeCount(UUID locationId) {
    return locationId == null
        ? categories.countByLocationIdIsNullAndArchivedAtIsNull()
        : categories.countByLocationIdAndArchivedAtIsNull(locationId);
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
}

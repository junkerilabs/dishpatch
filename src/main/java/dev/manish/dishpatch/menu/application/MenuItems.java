package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.menu.KitchenMark;
import dev.manish.dishpatch.menu.MenuChanged;
import dev.manish.dishpatch.menu.domain.Availability;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.MenuItemLocationOverride;
import dev.manish.dishpatch.menu.domain.OfferedFor;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemLocationOverrideRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.media.ImageUploads;
import dev.manish.dishpatch.shared.media.StoredImage;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Managers manage menu items, their prices and whether they can be ordered (KAN-88). An item on the
 * shared menu can have each location's own price and availability, so a chain with one menu keeps
 * one item per dish (the menu model Manish chose on Dec 19). Owners change any item; managers
 * change their own locations' items and their locations' settings for shared items (BR-007). Every
 * change raises the menu revision and publishes {@link MenuChanged}.
 */
@Service
public class MenuItems {

  private final MenuItemRepository items;
  private final MenuCategoryRepository categories;
  private final MenuItemLocationOverrideRepository overrides;
  private final MenuAccess access;
  private final ImageUploads uploads;
  private final EntityManager entities;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param items reads and saves items
   * @param categories reads the categories items belong to
   * @param overrides reads and saves locations' settings for shared items
   * @param access checks who may change what, and records each change
   * @param uploads deletes pictures no item shows any more
   * @param entities re-reads a row once its menu is locked
   * @param clock the time archives and sold-out times are checked against
   */
  MenuItems(
      MenuItemRepository items,
      MenuCategoryRepository categories,
      MenuItemLocationOverrideRepository overrides,
      MenuAccess access,
      ImageUploads uploads,
      EntityManager entities,
      Clock clock) {
    this.items = items;
    this.categories = categories;
    this.overrides = overrides;
    this.access = access;
    this.uploads = uploads;
    this.entities = entities;
    this.clock = clock;
  }

  /**
   * A category's items, active ones by position and then archived ones by name. A manager sees the
   * shared items and their own locations' items, not other locations'.
   *
   * @param staff the signed-in owner or manager
   * @param categoryId the category
   * @return the items
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} for an unknown category, or
   *     {@link LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} for another location's category
   */
  @Transactional(readOnly = true)
  public List<MenuItem> list(StaffMember staff, UUID categoryId) {
    MenuCategory category = category(categoryId);
    category.getLocationId().ifPresent(location -> access.requireEditorOf(staff, location));
    return items.findByCategoryIdOrderBySortOrderAscNameAsc(categoryId).stream()
        .filter(item -> item.getLocationId().map(staff::worksAt).orElse(true))
        .toList();
  }

  /**
   * Adds an item at the end of its category.
   *
   * @param staff the signed-in owner or manager
   * @param draft the new item
   * @return the new item
   * @throws DomainException with {@link MenuErrorCode#ITEM_LOCATION_MISMATCH} when a location's
   *     item is put in another location's category, or a shared item in a location's category
   */
  @Transactional
  public MenuItem create(StaffMember staff, ItemDraft draft) {
    MenuCategory category = category(draft.categoryId());
    UUID categoryLocation = category.getLocationId().orElse(null);
    if (categoryLocation != null && !categoryLocation.equals(draft.locationId())) {
      throw new DomainException(
          MenuErrorCode.ITEM_LOCATION_MISMATCH,
          "An item in a location's category belongs to that location");
    }
    access.requireEditor(staff, draft.locationId());
    lock(categoryLocation, draft.locationId());
    entities.refresh(category);
    if (category.isArchived()) {
      throw new DomainException(
          MenuErrorCode.CATEGORY_ARCHIVED, "Restore the category before adding items to it");
    }
    MenuLimits.requireItemRoom(activeCount(draft.locationId()));
    int position = activeIn(draft.categoryId()).size();
    MenuItem item =
        draft.locationId() == null
            ? MenuItem.brandWide(
                draft.categoryId(), draft.name(), draft.description(), draft.price(), position)
            : MenuItem.forLocation(
                draft.categoryId(),
                draft.locationId(),
                draft.name(),
                draft.description(),
                draft.price(),
                position);
    item.tag(draft.tags());
    item.showImage(draft.imageUrl());
    item.markForKitchen(draft.mark());
    MenuItem saved = items.saveAndFlush(item);
    access.changed(draft.locationId());
    return saved;
  }

  /**
   * Changes an item's details. A part left empty keeps its value.
   *
   * @param staff the signed-in owner or manager
   * @param itemId the item
   * @param precondition the version the caller last read
   * @param changes the parts to change
   * @return the changed item
   */
  @Transactional
  public MenuItem update(
      StaffMember staff, UUID itemId, IfMatch precondition, ItemChanges changes) {
    MenuItem item = editable(staff, itemId, precondition);
    BigDecimal price = item.getPrice();
    item.describe(
        changes.name().orElse(item.getName()),
        changes.description().orElseGet(() -> item.getDescription().orElse("")));
    changes.price().ifPresent(item::reprice);
    changes.tags().ifPresent(item::tag);
    item.markForKitchen(changes.mark().apply(item.getKitchenMark()));
    changes.imageUrl().flatMap(item::showImage).ifPresent(uploads::scheduleDelete);
    access.auditPrice(staff, "menu_item", itemId, item.getName(), price, item.getPrice());
    return save(item);
  }

  /**
   * Checks that the worker may change an item, before a picture for it is signed or read.
   *
   * @param staff the signed-in owner or manager
   * @param itemId the item
   */
  @Transactional(readOnly = true)
  public void requireEditor(StaffMember staff, UUID itemId) {
    access.requireEditorOf(staff, item(itemId).getLocationId().orElse(null));
  }

  /**
   * Shows a checked upload on an item.
   *
   * @param staff the signed-in owner or manager
   * @param itemId the item
   * @param precondition the version the caller last read
   * @param image the checked upload
   * @return the changed item
   */
  @Transactional
  public MenuItem showUpload(
      StaffMember staff, UUID itemId, IfMatch precondition, StoredImage image) {
    MenuItem item = editable(staff, itemId, precondition);
    item.showUpload(image).ifPresent(uploads::scheduleDelete);
    return save(item);
  }

  /**
   * Sets whether an item can be ordered, everywhere it shows.
   *
   * @param staff the signed-in owner or manager
   * @param itemId the item
   * @param precondition the version the caller last read
   * @param availability available, hidden or sold out
   * @param soldOutUntil when a sold-out item comes back by itself, or {@code null} for not until
   *     someone marks it available
   * @return the changed item
   */
  @Transactional
  public MenuItem setAvailability(
      StaffMember staff,
      UUID itemId,
      IfMatch precondition,
      Availability availability,
      Instant soldOutUntil) {
    MenuItem item = editable(staff, itemId, precondition);
    checkAvailability(availability, soldOutUntil);
    if (availability != Availability.SOLD_OUT) {
      item.makeAvailable(availability);
    } else if (soldOutUntil == null) {
      item.soldOut();
    } else {
      item.soldOutUntil(soldOutUntil);
    }
    return save(item);
  }

  /**
   * Chooses whether an item is for everyday orders, catering or both, and how many of it a catering
   * order may ask for (KAN-302).
   *
   * @param staff the signed-in owner or manager
   * @param itemId the item
   * @param precondition the version the caller last read
   * @param offeredFor the menus, or null to follow the item's category
   * @param minQuantity the fewest in a catering order, or null for one
   * @param maxQuantity the most in a catering order, or null for the overall limit
   * @return the changed item
   */
  @Transactional
  public MenuItem cater(
      StaffMember staff,
      UUID itemId,
      IfMatch precondition,
      OfferedFor offeredFor,
      Integer minQuantity,
      Integer maxQuantity) {
    MenuItem item = editable(staff, itemId, precondition);
    item.cater(offeredFor, minQuantity, maxQuantity);
    access.auditCatering(staff, "menu_item", itemId);
    return save(item);
  }

  /**
   * Takes an item off the menu; past orders keep their own copy of it. The rest of its category
   * closes the gap. Archiving an archived item changes nothing.
   *
   * @param staff the signed-in owner or manager
   * @param itemId the item
   * @param precondition the version the caller last read
   * @return the archived item
   */
  @Transactional
  public MenuItem archive(StaffMember staff, UUID itemId, IfMatch precondition) {
    MenuItem item = editable(staff, itemId, precondition);
    if (item.isArchived()) {
      return item;
    }
    item.archive(clock.instant());
    items.flush();
    renumber(activeIn(item.getCategoryId()));
    return save(item);
  }

  /**
   * Puts an archived item back at the end of its category. Restoring an active item changes
   * nothing.
   *
   * @param staff the signed-in owner or manager
   * @param itemId the item
   * @param precondition the version the caller last read
   * @return the restored item
   */
  @Transactional
  public MenuItem restore(StaffMember staff, UUID itemId, IfMatch precondition) {
    MenuItem item = editable(staff, itemId, precondition);
    if (!item.isArchived()) {
      return item;
    }
    if (category(item.getCategoryId()).isArchived()) {
      throw new DomainException(
          MenuErrorCode.CATEGORY_ARCHIVED, "Restore the item's category first");
    }
    MenuLimits.requireItemRoom(activeCount(item.getLocationId().orElse(null)));
    item.restore(activeIn(item.getCategoryId()).size());
    return save(item);
  }

  /**
   * Puts a category's active items in a new order, all in one transaction.
   *
   * @param staff the signed-in owner or manager of the category
   * @param categoryId the category
   * @param itemIds every active item of the category, once each, in the new order
   * @throws DomainException with {@link MenuErrorCode#ITEM_ORDER_MISMATCH} when the list is not
   *     exactly the category's active items
   */
  @Transactional
  public void reorder(StaffMember staff, UUID categoryId, List<UUID> itemIds) {
    UUID location = category(categoryId).getLocationId().orElse(null);
    access.requireEditorOf(staff, location);
    access.lock(location);
    List<MenuItem> active = activeIn(categoryId);
    if (itemIds.size() != active.size()
        || !new HashSet<>(itemIds)
            .equals(new HashSet<>(active.stream().map(MenuItem::getId).toList()))) {
      throw new DomainException(
          MenuErrorCode.ITEM_ORDER_MISMATCH,
          "List every active item of this category once; it may have changed since you read it");
    }
    renumber(
        itemIds.stream()
            .map(id -> active.stream().filter(i -> i.getId().equals(id)).findFirst().orElseThrow())
            .toList());
    access.changed(location);
  }

  /**
   * The locations' own settings for a shared item that the worker may see: every location's for an
   * owner, their own for a manager.
   *
   * @param staff the signed-in owner or manager
   * @param itemId the item
   * @return the settings, by location
   */
  @Transactional(readOnly = true)
  public List<MenuItemLocationOverride> locationSettings(StaffMember staff, UUID itemId) {
    item(itemId);
    return overrides.findByItemIdOrderByLocationId(itemId).stream()
        .filter(override -> staff.worksAt(override.getLocationId()))
        .toList();
  }

  /**
   * Sets one location's own price and availability for a shared item, replacing what it had. A
   * {@code null} part uses the item's own value.
   *
   * @param staff the signed-in owner or manager of the location
   * @param itemId the shared item
   * @param locationId the location
   * @param settings the location's price and availability
   * @return the location's settings
   * @throws DomainException with {@link MenuErrorCode#ITEM_NOT_SHARED} for an item that already
   *     belongs to one location
   */
  @Transactional
  public MenuItemLocationOverride setLocationSettings(
      StaffMember staff, UUID itemId, UUID locationId, LocationSettings settings) {
    MenuItem item = item(itemId);
    if (item.getLocationId().isPresent()) {
      throw new DomainException(
          MenuErrorCode.ITEM_NOT_SHARED, "Change a location's own item directly");
    }
    access.requireLocation(staff, locationId);
    checkAvailability(settings.availability(), settings.soldOutUntil());
    access.lock(locationId);
    MenuItemLocationOverride override =
        overrides
            .findByItemIdAndLocationId(itemId, locationId)
            .orElseGet(() -> new MenuItemLocationOverride(item, locationId));
    BigDecimal price = override.getPrice().orElse(null);
    if (settings.price() == null) {
      override.clearPrice();
    } else {
      override.reprice(settings.price());
    }
    if (settings.availability() == null) {
      override.clearAvailability();
    } else if (settings.availability() != Availability.SOLD_OUT) {
      override.makeAvailable(settings.availability());
    } else if (settings.soldOutUntil() == null) {
      override.soldOut();
    } else {
      override.soldOutUntil(settings.soldOutUntil());
    }
    MenuItemLocationOverride saved = overrides.saveAndFlush(override);
    auditLocationPrice(staff, item, locationId, price, saved.getPrice().orElse(null));
    access.changed(locationId);
    return saved;
  }

  /**
   * Removes a location's own settings for a shared item, so it uses the item's price and
   * availability again. Removing settings that do not exist changes nothing.
   *
   * @param staff the signed-in owner or manager of the location
   * @param itemId the shared item
   * @param locationId the location
   */
  @Transactional
  public void clearLocationSettings(StaffMember staff, UUID itemId, UUID locationId) {
    MenuItem item = item(itemId);
    access.requireEditorOf(staff, locationId);
    access.lock(locationId);
    overrides
        .findByItemIdAndLocationId(itemId, locationId)
        .ifPresent(override -> {
          overrides.delete(override);
          auditLocationPrice(staff, item, locationId, override.getPrice().orElse(null), null);
          access.changed(locationId);
        });
  }

  /** One location's own price for a shared item; without one it charges the item's price. */
  private void auditLocationPrice(
      StaffMember staff, MenuItem item, UUID locationId, BigDecimal before, BigDecimal after) {
    String label = "%s at location %s".formatted(item.getName(), locationId);
    access.auditPrice(staff, "menu_item", item.getId(), label, before, after);
  }

  private void checkAvailability(Availability availability, Instant soldOutUntil) {
    if (soldOutUntil == null) {
      return;
    }
    if (availability != Availability.SOLD_OUT) {
      throw new DomainException(
          MenuErrorCode.INVALID_AVAILABILITY, "Only a sold-out item has a time it comes back");
    }
    if (!soldOutUntil.isAfter(clock.instant())) {
      throw new DomainException(
          MenuErrorCode.INVALID_AVAILABILITY, "The time a sold-out item comes back has passed");
    }
  }

  /**
   * Locks the menus a change to items touches before any row is read for it: the category's menu,
   * whose positions the change may move, and the item's own menu when it differs. The brand-wide
   * menu always comes first, so two changes never wait on each other's locks.
   *
   * @param categoryLocation the category's location, or {@code null} for the brand-wide menu
   * @param itemLocation the item's location, or {@code null} for a shared item
   */
  private void lock(UUID categoryLocation, UUID itemLocation) {
    access.lock(categoryLocation);
    if (!Objects.equals(categoryLocation, itemLocation)) {
      access.lock(itemLocation);
    }
  }

  private void renumber(List<MenuItem> inOrder) {
    for (int position = 0; position < inOrder.size(); position++) {
      MenuItem item = inOrder.get(position);
      if (item.getSortOrder().orElse(-1) != position) {
        item.moveTo(item.getCategoryId(), position);
      }
    }
    items.flush();
  }

  private long activeCount(UUID locationId) {
    return locationId == null
        ? items.countByLocationIdIsNullAndArchivedAtIsNull()
        : items.countByLocationIdAndArchivedAtIsNull(locationId);
  }

  private List<MenuItem> activeIn(UUID categoryId) {
    return items.findByCategoryIdOrderBySortOrderAscNameAsc(categoryId).stream()
        .filter(item -> !item.isArchived())
        .toList();
  }

  private MenuItem editable(StaffMember staff, UUID itemId, IfMatch precondition) {
    MenuItem item = item(itemId);
    access.requireEditorOf(staff, item.getLocationId().orElse(null));
    lock(
        category(item.getCategoryId()).getLocationId().orElse(null),
        item.getLocationId().orElse(null));
    entities.refresh(item);
    precondition.check(item.getVersion());
    return item;
  }

  private MenuItem save(MenuItem item) {
    MenuItem saved = items.saveAndFlush(item);
    access.changed(item.getLocationId().orElse(null));
    return saved;
  }

  private MenuItem item(UUID itemId) {
    return items.findById(itemId).orElseThrow(() -> MenuAccess.notFound("No such item"));
  }

  private MenuCategory category(UUID categoryId) {
    return categories
        .findById(categoryId)
        .orElseThrow(() -> MenuAccess.notFound("No such category"));
  }

  /**
   * A new item.
   *
   * @param categoryId the category it shows in
   * @param locationId the location it belongs to, or {@code null} for the shared menu
   * @param name the name customers read
   * @param description the text under it, possibly empty
   * @param price its price, at most 2 decimals
   * @param tags search tags, possibly none
   * @param imageUrl an https picture, or {@code null}
   * @param mark how it shows on the kitchen's tickets, where it doesn't follow its category
   */
  public record ItemDraft(
      UUID categoryId,
      UUID locationId,
      String name,
      String description,
      BigDecimal price,
      List<String> tags,
      String imageUrl,
      KitchenMark mark) {

    /** Fills in empty values for the optional parts. */
    public ItemDraft {
      Objects.requireNonNull(categoryId, "categoryId");
      description = Objects.requireNonNullElse(description, "");
      tags = List.copyOf(Objects.requireNonNullElse(tags, List.of()));
      imageUrl = Objects.requireNonNullElse(imageUrl, "");
      Objects.requireNonNull(mark, "mark");
    }
  }

  /**
   * The parts of an item to change; an empty part keeps its value.
   *
   * @param name the new name
   * @param description the new description; an empty string removes it
   * @param price the new price
   * @param tags the new tags, replacing the old ones
   * @param imageUrl the new picture; an empty string removes it
   * @param mark changes how it shows on the kitchen's tickets
   */
  public record ItemChanges(
      Optional<String> name,
      Optional<String> description,
      Optional<BigDecimal> price,
      Optional<List<String>> tags,
      Optional<String> imageUrl,
      UnaryOperator<KitchenMark> mark) {}

  /**
   * A location's own price and availability for a shared item. A {@code null} part uses the item's
   * own value.
   *
   * @param price the location's price
   * @param availability the location's availability
   * @param soldOutUntil when a sold-out item comes back at the location by itself
   */
  public record LocationSettings(
      BigDecimal price, Availability availability, Instant soldOutUntil) {}
}

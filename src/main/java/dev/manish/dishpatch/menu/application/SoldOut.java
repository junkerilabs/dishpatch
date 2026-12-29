package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.menu.domain.Availability;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.MenuItemLocationOverride;
import dev.manish.dishpatch.menu.domain.ModifierChoice;
import dev.manish.dishpatch.menu.domain.ModifierChoiceLocation;
import dev.manish.dishpatch.menu.domain.ModifierGroup;
import dev.manish.dishpatch.menu.infrastructure.MenuItemLocationOverrideRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierChoiceLocationRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What a location has run out of (KAN-368). Whoever works there marks an item or a choice sold out,
 * or back, for that location alone. Nothing else on the menu changes: an item a manager hid stays
 * hidden, and prices are never touched.
 *
 * <p>Each change first takes the location's menu lock, so two people marking the same item leave
 * one row and the last one's answer.
 */
@Service
public class SoldOut {

  private final MenuItemRepository items;
  private final MenuItemLocationOverrideRepository overrides;
  private final ModifierGroupRepository groups;
  private final ModifierChoiceLocationRepository choiceLocations;
  private final MenuAccess access;
  private final Clock clock;

  SoldOut(
      MenuItemRepository items,
      MenuItemLocationOverrideRepository overrides,
      ModifierGroupRepository groups,
      ModifierChoiceLocationRepository choiceLocations,
      MenuAccess access,
      Clock clock) {
    this.items = items;
    this.overrides = overrides;
    this.groups = groups;
    this.choiceLocations = choiceLocations;
    this.access = access;
    this.clock = clock;
  }

  /**
   * Marks an item sold out at a location.
   *
   * @param staff who asks: someone who works at the location, or a device paired to it
   * @param locationId the location
   * @param itemId the item, shared or the location's own
   * @param until when it comes back by itself, or empty for not until someone marks it back
   * @throws DomainException with {@link MenuErrorCode#ITEM_HIDDEN} for an item the location does
   *     not show, or {@link MenuErrorCode#INVALID_AVAILABILITY} for a time that has passed
   */
  @Transactional
  public void markItem(StaffMember staff, UUID locationId, UUID itemId, Optional<Instant> until) {
    if (until.isPresent() && !until.get().isAfter(clock.instant())) {
      throw new DomainException(
          MenuErrorCode.INVALID_AVAILABILITY, "The time a sold-out item comes back has passed");
    }
    MenuItem item = shownItem(staff, locationId, itemId);
    if (item.getLocationId().isPresent()) {
      until.ifPresentOrElse(item::soldOutUntil, item::soldOut);
      items.saveAndFlush(item);
    } else {
      MenuItemLocationOverride own =
          override(item, locationId)
              .orElseGet(() -> new MenuItemLocationOverride(item, locationId));
      until.ifPresentOrElse(own::soldOutUntil, own::soldOut);
      overrides.saveAndFlush(own);
    }
    access.auditSoldOut(staff, "menu_item", itemId, item.getName(), locationId, true);
    access.changed(locationId);
  }

  /**
   * Marks an item back at a location. A shared item uses its own availability again, or is offered
   * at this location alone while the brand's is sold out.
   *
   * @param staff who asks: someone who works at the location, or a device paired to it
   * @param locationId the location
   * @param itemId the item, shared or the location's own
   * @throws DomainException with {@link MenuErrorCode#ITEM_HIDDEN} for an item the location does
   *     not show, since only a manager shows it again
   */
  @Transactional
  public void bringItemBack(StaffMember staff, UUID locationId, UUID itemId) {
    MenuItem item = shownItem(staff, locationId, itemId);
    if (item.getLocationId().isPresent()) {
      item.makeAvailable(Availability.AVAILABLE);
      items.saveAndFlush(item);
    } else {
      bringBack(item, locationId);
    }
    access.auditSoldOut(staff, "menu_item", itemId, item.getName(), locationId, false);
    access.changed(locationId);
  }

  private void bringBack(MenuItem item, UUID locationId) {
    Optional<MenuItemLocationOverride> own = override(item, locationId);
    if (item.availabilityAt(clock.instant()) == Availability.AVAILABLE) {
      // Nothing of the location's own is left, so hiding the item for every location later still
      // hides it here.
      own.ifPresent(MenuItemLocationOverride::clearAvailability);
      own.ifPresent(overrides::saveAndFlush);
      return;
    }
    MenuItemLocationOverride here =
        own.orElseGet(() -> new MenuItemLocationOverride(item, locationId));
    here.makeAvailable(Availability.AVAILABLE);
    overrides.saveAndFlush(here);
  }

  /**
   * Marks a modifier choice sold out at a location, or back.
   *
   * @param staff who asks: someone who works at the location, or a device paired to it
   * @param locationId the location
   * @param choiceId the choice, of a shared group or the location's own
   * @param soldOut whether it is sold out
   */
  @Transactional
  public void markChoice(StaffMember staff, UUID locationId, UUID choiceId, boolean soldOut) {
    access.requireLocation(staff, locationId);
    access.lock(locationId);
    ModifierGroup group =
        groups
            .findByChoice(choiceId)
            .filter(found -> !found.isArchived() && isAt(found.getLocationId(), locationId))
            .orElseThrow(() -> MenuAccess.notFound("No such choice"));
    ModifierChoice choice =
        group
            .choice(choiceId)
            .filter(found -> !found.isArchived())
            .orElseThrow(() -> MenuAccess.notFound("No such choice"));
    if (group.getLocationId().isPresent()) {
      choice.makeAvailable(!soldOut);
      groups.saveAndFlush(group);
    } else {
      markShared(choice, locationId, soldOut);
    }
    access.auditSoldOut(staff, "modifier_choice", choiceId, choice.getName(), locationId, soldOut);
    access.changed(locationId);
  }

  private void markShared(ModifierChoice choice, UUID locationId, boolean soldOut) {
    Optional<ModifierChoiceLocation> own =
        choiceLocations.findByChoiceIdAndLocationId(choice.getId(), locationId);
    if (choice.isAvailable() != soldOut) {
      // The choice's own availability already says it.
      own.ifPresent(choiceLocations::delete);
      return;
    }
    ModifierChoiceLocation here =
        own.orElseGet(() -> new ModifierChoiceLocation(choice.getId(), locationId, !soldOut));
    here.makeAvailable(!soldOut);
    choiceLocations.saveAndFlush(here);
  }

  /** Locks the location's menu and reads an item that it shows. */
  private MenuItem shownItem(StaffMember staff, UUID locationId, UUID itemId) {
    access.requireLocation(staff, locationId);
    access.lock(locationId);
    MenuItem item =
        items
            .findById(itemId)
            .filter(found -> !found.isArchived() && isAt(found.getLocationId(), locationId))
            .orElseThrow(() -> MenuAccess.notFound("No such item"));
    Instant now = clock.instant();
    Availability availability =
        override(item, locationId)
            .flatMap(own -> own.availabilityAt(now))
            .orElseGet(() -> item.availabilityAt(now));
    if (availability == Availability.HIDDEN) {
      throw new DomainException(
          MenuErrorCode.ITEM_HIDDEN, "A manager took this item off the location's menu");
    }
    return item;
  }

  private Optional<MenuItemLocationOverride> override(MenuItem item, UUID locationId) {
    return overrides.findByItemIdAndLocationId(item.getId(), locationId);
  }

  private static boolean isAt(Optional<UUID> owner, UUID locationId) {
    return owner.isEmpty() || owner.get().equals(locationId);
  }
}

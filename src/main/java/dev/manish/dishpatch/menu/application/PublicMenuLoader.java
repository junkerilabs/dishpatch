package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.menu.application.PublicMenu.PublicCategory;
import dev.manish.dishpatch.menu.application.PublicMenu.PublicChoice;
import dev.manish.dishpatch.menu.application.PublicMenu.PublicItem;
import dev.manish.dishpatch.menu.application.PublicMenu.PublicModifierGroup;
import dev.manish.dishpatch.menu.domain.Availability;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.MenuItemLocationOverride;
import dev.manish.dishpatch.menu.domain.ModifierChoice;
import dev.manish.dishpatch.menu.domain.ModifierChoiceLocation;
import dev.manish.dishpatch.menu.domain.ModifierGroup;
import dev.manish.dishpatch.menu.domain.OfferedFor;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemLocationOverrideRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuRevisions.Revisions;
import dev.manish.dishpatch.menu.infrastructure.ModifierChoiceLocationRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/**
 * Builds a location's {@link PublicMenu} in five queries, however large the menu: categories, items
 * with the groups they offer, the location's item settings, modifier groups with their choices, and
 * the location's choice settings. Runs inside the caller's transaction.
 */
@Component
class PublicMenuLoader {

  private final MenuCategoryRepository categories;
  private final MenuItemRepository items;
  private final MenuItemLocationOverrideRepository overrides;
  private final ModifierGroupRepository groups;
  private final ModifierChoiceLocationRepository choiceLocations;

  PublicMenuLoader(
      MenuCategoryRepository categories,
      MenuItemRepository items,
      MenuItemLocationOverrideRepository overrides,
      ModifierGroupRepository groups,
      ModifierChoiceLocationRepository choiceLocations) {
    this.categories = categories;
    this.items = items;
    this.overrides = overrides;
    this.groups = groups;
    this.choiceLocations = choiceLocations;
  }

  /**
   * Builds a location's menu as it reads at a moment.
   *
   * @param locationId the location
   * @param revisions the menu revisions read in the same transaction
   * @param now the moment sold-out times are checked against
   * @return the menu and how long it stays as built
   */
  Snapshot load(UUID locationId, Revisions revisions, Instant now) {
    List<MenuItem> candidates = items.findShownAt(locationId);
    Map<UUID, MenuItemLocationOverride> own =
        overrides.findByLocationId(locationId).stream()
            .collect(Collectors.toMap(MenuItemLocationOverride::getItemId, Function.identity()));
    Map<UUID, PublicModifierGroup> offered = modifierGroups(locationId);

    Map<UUID, List<MenuItem>> byCategory =
        candidates.stream().collect(Collectors.groupingBy(MenuItem::getCategoryId));
    List<PublicCategory> everyday = new ArrayList<>();
    List<PublicCategory> catering = new ArrayList<>();
    List<PublicCategory> staff = new ArrayList<>();
    for (MenuCategory category : categories.findShownAt(locationId)) {
      List<PublicItem> forEveryday = new ArrayList<>();
      List<PublicItem> forCatering = new ArrayList<>();
      List<PublicItem> forStaff = new ArrayList<>();
      for (MenuItem item : byCategory.getOrDefault(category.getId(), List.of())) {
        // An item follows its category unless it chose for itself (KAN-302).
        OfferedFor menus = item.getOfferedFor().orElse(category.getOfferedFor());
        MenuItemLocationOverride here = own.get(item.getId());
        if (menus.everyday()) {
          shown(item, here, offered, now, Shown.EVERYDAY).ifPresent(forEveryday::add);
          shown(item, here, offered, now, Shown.TO_STAFF).ifPresent(forStaff::add);
        }
        if (menus.catering()) {
          shown(item, here, offered, now, Shown.CATERING).ifPresent(forCatering::add);
        }
      }
      show(everyday, category, forEveryday);
      show(catering, category, forCatering);
      show(staff, category, forStaff);
    }

    // The menu reads the same until the next sold-out time passes; the last one that passed tells
    // two builds with the same revisions apart.
    List<Instant> soldOutTimes =
        Stream.concat(
                candidates.stream().map(MenuItem::getSoldOutUntil),
                own.values().stream().map(MenuItemLocationOverride::getSoldOutUntil))
            .flatMap(Optional::stream)
            .toList();
    Instant lastPassed =
        soldOutTimes.stream()
            .filter(time -> !time.isAfter(now))
            .max(Comparator.naturalOrder())
            .orElse(Instant.EPOCH);
    Instant validUntil =
        soldOutTimes.stream()
            .filter(time -> time.isAfter(now))
            .min(Comparator.naturalOrder())
            .orElse(Instant.MAX);
    return new Snapshot(
        revisions,
        lastPassed,
        validUntil,
        menu(locationId, everyday, offered),
        menu(locationId, catering, offered),
        menu(locationId, staff, offered));
  }

  /**
   * A menu with only the groups its own items offer, so a group of a hidden item, or of the other
   * menu, is not shown (KAN-281).
   */
  private static PublicMenu menu(
      UUID locationId, List<PublicCategory> shown, Map<UUID, PublicModifierGroup> offered) {
    Set<UUID> used =
        shown.stream()
            .flatMap(category -> category.items().stream())
            .flatMap(item -> item.modifierGroupIds().stream())
            .collect(Collectors.toSet());
    return new PublicMenu(
        locationId,
        shown,
        offered.values().stream().filter(group -> used.contains(group.id())).toList());
  }

  /** Adds a category to a menu, unless none of its items are on that menu. */
  private static void show(
      List<PublicCategory> menu, MenuCategory category, List<PublicItem> items) {
    if (!items.isEmpty()) {
      menu.add(
          new PublicCategory(
              category.getId(), category.getName(), category.getDescription().orElse(null), items));
    }
  }

  /** The active groups the location's items may offer, by name, with each choice's availability. */
  private Map<UUID, PublicModifierGroup> modifierGroups(UUID locationId) {
    Map<UUID, Boolean> availableHere =
        choiceLocations.findByLocationId(locationId).stream()
            .collect(
                Collectors.toMap(
                    ModifierChoiceLocation::getChoiceId, ModifierChoiceLocation::isAvailable));
    Map<UUID, PublicModifierGroup> offered = new LinkedHashMap<>();
    for (ModifierGroup group : groups.findShownAt(locationId)) {
      List<PublicChoice> choices =
          group.getChoices().stream()
              .filter(choice -> !choice.isArchived())
              .map(choice -> choice(choice, availableHere))
              .toList();
      offered.put(
          group.getId(),
          new PublicModifierGroup(
              group.getId(),
              group.getName(),
              group.getMinChoices(),
              group.getMaxChoices().isPresent() ? group.getMaxChoices().getAsInt() : null,
              group.isRepeatable(),
              choices));
    }
    return offered;
  }

  private static PublicChoice choice(ModifierChoice choice, Map<UUID, Boolean> availableHere) {
    return new PublicChoice(
        choice.getId(),
        choice.getName(),
        choice.getPriceDelta(),
        availableHere.getOrDefault(choice.getId(), choice.isAvailable()));
  }

  /**
   * An item as the location shows it, with the location's own price and availability where it set
   * them.
   *
   * @return the item, or empty when it is hidden at the location and the menu is not for staff
   */
  private static Optional<PublicItem> shown(
      MenuItem item,
      MenuItemLocationOverride own,
      Map<UUID, PublicModifierGroup> offered,
      Instant now,
      Shown where) {
    boolean ownAvailability = own != null && own.getAvailability().isPresent();
    Availability availability =
        ownAvailability ? own.availabilityAt(now).orElseThrow() : item.availabilityAt(now);
    if (availability == Availability.HIDDEN && where != Shown.TO_STAFF) {
      return Optional.empty();
    }
    Optional<Instant> soldOutUntil =
        ownAvailability ? own.getSoldOutUntil() : item.getSoldOutUntil();
    return Optional.of(
        new PublicItem(
            item.getId(),
            item.getCategoryId(),
            item.getName(),
            item.getDescription().orElse(null),
            own == null ? item.getPrice() : own.getPrice().orElse(item.getPrice()),
            item.getTags(),
            item.getImageUrl().orElse(null),
            availability != Availability.SOLD_OUT,
            availability == Availability.SOLD_OUT ? soldOutUntil.orElse(null) : null,
            item.getModifierGroupIds().stream().filter(offered::containsKey).toList(),
            where == Shown.CATERING ? item.getCateringMinQuantity().orElse(null) : null,
            where == Shown.CATERING ? item.getCateringMaxQuantity().orElse(null) : null));
  }

  /** Which menu an item is built for. */
  private enum Shown {
    EVERYDAY,
    CATERING,
    TO_STAFF
  }

  /**
   * A built menu and what it was built from.
   *
   * @param revisions the menu revisions it was built at
   * @param lastPassed the latest sold-out time that had passed when it was built, or the epoch
   * @param validUntil the next sold-out time, when the menu stops reading as built
   * @param menu the everyday menu
   * @param cateringMenu the catering menu, whether or not the location takes catering orders
   * @param staffMenu the everyday menu with the items hidden from the website (KAN-367)
   */
  record Snapshot(
      Revisions revisions,
      Instant lastPassed,
      Instant validUntil,
      PublicMenu menu,
      PublicMenu cateringMenu,
      PublicMenu staffMenu) {

    /**
     * Whether the menu still reads as built.
     *
     * @param current the revisions now
     * @param now the time now
     * @return true when nothing it shows has changed
     */
    boolean holdsAt(Revisions current, Instant now) {
      return revisions.equals(current) && now.isBefore(validUntil);
    }

    /**
     * The tag that tells this menu apart from every other version of the location's menu.
     *
     * @return the tag's value, without quotes
     */
    String tag() {
      // Seconds and nanoseconds, so two sold-out times a few microseconds apart get two tags.
      return "%d.%d.%d.%d"
          .formatted(
              revisions.brand(),
              revisions.location(),
              lastPassed.getEpochSecond(),
              lastPassed.getNano());
    }
  }
}

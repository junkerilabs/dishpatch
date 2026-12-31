package dev.manish.dishpatch.menu.api;

import dev.manish.dishpatch.location.NamedLocations;
import dev.manish.dishpatch.location.NamedLocations.NamedLocation;
import dev.manish.dishpatch.menu.application.PublicMenu;
import dev.manish.dishpatch.menu.application.PublicMenu.PublicCategory;
import dev.manish.dishpatch.menu.application.PublicMenu.PublicItem;
import dev.manish.dishpatch.menu.application.PublicMenu.PublicModifierGroup;
import dev.manish.dishpatch.menu.application.PublicMenus;
import dev.manish.dishpatch.shared.mcp.ToolCaller;
import dev.manish.dishpatch.shared.mcp.ToolText;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** What a chat assistant may ask about the menu (KAN-397): what staff can sell now. */
@Component
public class MenuTools {

  /** The most items one answer about a menu holds. */
  static final int MOST_ITEMS = 400;

  /** The most items one search finds, at all locations together. */
  static final int MOST_FOUND = 40;

  private static final int MOST_LOCATIONS = 20;

  private final ToolCaller caller;
  private final NamedLocations locations;
  private final PublicMenus menus;

  /**
   * Creates the tools.
   *
   * @param caller whom they answer
   * @param locations finds the locations by name
   * @param menus reads the menus
   */
  MenuTools(ToolCaller caller, NamedLocations locations, PublicMenus menus) {
    this.caller = caller;
    this.locations = locations;
    this.menus = menus;
  }

  /**
   * A location's menu, or what each location's menu holds.
   *
   * @param location only this location
   * @return the menus
   */
  @McpTool(
      name = "dishpatch_get_menu",
      title = "Menu and sold-out items",
      description =
          "Shows the menu now: categories, items with their prices, and what is sold out. With one"
              + " location it lists every item; with several it gives each one's categories and"
              + " sold-out items, so name a location to see its prices. The catering menu is not"
              + " part of it. To find one dish, search the menu instead.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Menu and sold-out items",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public MenusAnswer getMenu(
      @McpToolParam(
              required = false,
              description = "The name of one location. Leave it out for all of the person's.")
          @Nullable String location) {
    List<NamedLocation> chosen = locations.choose(caller.person(), location);
    boolean items = chosen.size() == 1;
    return new MenusAnswer(
        chosen.stream()
            .limit(MOST_LOCATIONS)
            .map(place ->
                LocationMenu.of(
                    place, menus.readForStaff(place.id()).menu(), website(place), items))
            .toList(),
        Math.max(0, chosen.size() - MOST_LOCATIONS));
  }

  /**
   * Finds items by name or tag.
   *
   * @param words what to look for
   * @param location only this location
   * @return the items at each location
   */
  @McpTool(
      name = "dishpatch_search_menu_items",
      title = "Find a dish",
      description =
          "Finds dishes and drinks on the menu by the words of their names and tags, best match"
              + " first, with each one's price, whether it is sold out, and its options. Use it for"
              + " what something costs or whether it can be ordered now.",
      generateOutputSchema = true,
      annotations =
          @McpAnnotations(
              title = "Find a dish",
              readOnlyHint = true,
              destructiveHint = false,
              idempotentHint = true,
              openWorldHint = false))
  public FoundAnswer searchMenuItems(
      @McpToolParam(description = "Words of the name or tag, such as chicken momo.") String words,
      @McpToolParam(
              required = false,
              description = "The name of one location. Leave it out for all of the person's.")
          @Nullable String location) {
    List<NamedLocation> chosen = locations.choose(caller.person(), location);
    List<FoundItem> found = new ArrayList<>();
    for (NamedLocation place : chosen) {
      if (found.size() < MOST_FOUND) {
        found.addAll(found(place, words));
      }
    }
    return new FoundAnswer(
        chosen.stream().map(NamedLocation::name).toList(),
        found.stream().limit(MOST_FOUND).toList(),
        found.size() >= MOST_FOUND);
  }

  private List<FoundItem> found(NamedLocation place, String words) {
    List<PublicItem> items = menus.searchForStaff(place.id(), words);
    if (items.isEmpty()) {
      return List.of();
    }
    PublicMenu menu = menus.readForStaff(place.id()).menu();
    Map<UUID, String> categories =
        menu.categories().stream()
            .collect(Collectors.toMap(PublicCategory::id, PublicCategory::name));
    Map<UUID, PublicModifierGroup> groups =
        menu.modifierGroups().stream()
            .collect(Collectors.toMap(PublicModifierGroup::id, Function.identity()));
    Set<UUID> website = website(place);
    return items.stream()
        .map(item ->
            new FoundItem(
                place.name(),
                categories.get(item.categoryId()),
                MenuItem.of(item, place, website),
                item.description(),
                item.modifierGroupIds().stream()
                    .flatMap(id -> Optional.ofNullable(groups.get(id)).stream())
                    .map(group -> options(group, place))
                    .toList()))
        .toList();
  }

  private Set<UUID> website(NamedLocation place) {
    return menus.read(place.id()).menu().categories().stream()
        .flatMap(category -> category.items().stream())
        .map(PublicItem::id)
        .collect(Collectors.toSet());
  }

  private static String options(PublicModifierGroup group, NamedLocation place) {
    return "%s: %s"
        .formatted(
            group.name(),
            group.choices().stream()
                .map(choice ->
                    "%s%s%s"
                        .formatted(
                            choice.name(),
                            choice.priceDelta().signum() == 0
                                ? ""
                                : " (+%s)"
                                    .formatted(
                                        ToolText.money(choice.priceDelta(), place.currency())),
                            choice.available() ? "" : " (sold out)"))
                .collect(Collectors.joining(", ")));
  }

  /**
   * Menus.
   *
   * @param menus one for each location
   * @param locationsLeftOut how many more locations there are; name one to see its menu
   */
  public record MenusAnswer(List<LocationMenu> menus, int locationsLeftOut) {}

  /**
   * One location's menu.
   *
   * @param location the location
   * @param categories its categories in menu order
   * @param soldOut the names of what is sold out now
   * @param itemsLeftOut how many more items there are than are listed; search for these
   */
  public record LocationMenu(
      String location, List<Category> categories, List<String> soldOut, int itemsLeftOut) {

    static LocationMenu of(
        NamedLocation place, PublicMenu menu, Set<UUID> website, boolean withItems) {
      List<Category> categories = new ArrayList<>();
      int room = MOST_ITEMS;
      int all = 0;
      for (PublicCategory category : menu.categories()) {
        List<MenuItem> listed =
            category.items().stream()
                .limit(room)
                .map(item -> MenuItem.of(item, place, website))
                .toList();
        room -= listed.size();
        all += category.items().size();
        categories.add(
            new Category(category.name(), category.items().size(), withItems ? listed : null));
      }
      return new LocationMenu(
          place.name(),
          categories,
          menu.categories().stream()
              .flatMap(category -> category.items().stream())
              .filter(item -> !item.available())
              .map(PublicItem::name)
              .toList(),
          withItems ? Math.max(0, all - MOST_ITEMS) : 0);
    }
  }

  /**
   * A category.
   *
   * @param name its name
   * @param itemCount how many items it has
   * @param items the items; left out when the answer covers several locations
   */
  public record Category(String name, int itemCount, @Nullable List<MenuItem> items) {}

  /**
   * An item at a location's price.
   *
   * @param name its name
   * @param price what it costs before options
   * @param soldOut whether it can't be ordered now
   * @param soldOutUntil when it comes back by itself; left out when nobody set that
   * @param onWebsite whether guests see it on the website; staff can sell it either way
   */
  public record MenuItem(
      String name,
      String price,
      boolean soldOut,
      @Nullable String soldOutUntil,
      boolean onWebsite) {

    static MenuItem of(PublicItem item, NamedLocation place, Set<UUID> website) {
      return new MenuItem(
          item.name(),
          ToolText.money(item.price(), place.currency()),
          !item.available(),
          Optional.ofNullable(item.soldOutUntil())
              .map(until -> ToolText.time(until, place.timeZone()))
              .orElse(null),
          website.contains(item.id()));
    }
  }

  /**
   * What a search found.
   *
   * @param locations the locations looked at
   * @param items the items, by location and best match first
   * @param moreLikely whether there may be more; ask with other words or for one location
   */
  public record FoundAnswer(List<String> locations, List<FoundItem> items, boolean moreLikely) {}

  /**
   * An item a search found.
   *
   * @param location where it is sold
   * @param category its category
   * @param item its price and whether it can be ordered
   * @param description the text under it; left out when there is none
   * @param options each group of options with its choices
   */
  public record FoundItem(
      String location,
      String category,
      MenuItem item,
      @Nullable String description,
      List<String> options) {}
}

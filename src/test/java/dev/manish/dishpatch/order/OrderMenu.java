package dev.manish.dishpatch.order;

import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.ModifierGroup;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * The menu the order fixtures sell from: a burger with a cheese extra and a cola. Order lines point
 * at real menu items and choices, so tests that save orders save this menu first.
 *
 * @param burgerId the burger
 * @param colaId the cola
 * @param cheeseId the cheese extra
 */
public record OrderMenu(UUID burgerId, UUID colaId, UUID cheeseId) {

  /** The tables the menu lives in, children first, for tests that delete their rows. */
  public static final List<String> TABLES =
      List.of(
          "menu_item_modifier_groups",
          "menu_modifier_choices",
          "menu_modifier_groups",
          "menu_items",
          "menu_categories");

  /**
   * Saves the menu in the current tenant.
   *
   * @param categories saves the category
   * @param items saves the items
   * @param groups saves the extras
   * @return the saved ids
   */
  public static OrderMenu save(
      MenuCategoryRepository categories, MenuItemRepository items, ModifierGroupRepository groups) {
    UUID category = categories.save(MenuCategory.brandWide("Mains", "", 0)).getId();
    ModifierGroup extras = ModifierGroup.brandWide("Extras");
    extras.addChoice("Cheese", BigDecimal.ONE);
    UUID cheese = groups.saveAndFlush(extras).getChoices().get(0).getId();
    UUID burger =
        items.save(MenuItem.brandWide(category, "Burger", "", new BigDecimal("9.50"), 0)).getId();
    UUID cola =
        items.save(MenuItem.brandWide(category, "Cola", "", new BigDecimal("2.50"), 1)).getId();
    // skipcq: JAVA-W1035 a record with three fields, not a class of static members
    return new OrderMenu(burger, cola, cheese);
  }
}

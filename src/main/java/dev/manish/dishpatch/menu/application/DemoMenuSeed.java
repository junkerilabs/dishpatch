package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.menu.KitchenMark;
import dev.manish.dishpatch.menu.application.MenuItems.ItemDraft;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.seed.DemoSeed;
import dev.manish.dishpatch.shared.seed.DemoSeedConfiguration;
import dev.manish.dishpatch.shared.seed.DemoSeedStep;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** The demo seed's menu (KAN-27): a few priced items in two categories at the demo location. */
@Component
@Profile(DemoSeedConfiguration.PROFILE)
@Order(400)
public class DemoMenuSeed implements DemoSeedStep {

  /** The demo categories and their items, in menu order. */
  public static final List<DemoCategory> MENU =
      List.of(
          new DemoCategory(
              "Starters",
              List.of(
                  new DemoItem("Garlic Bread", new BigDecimal("5.50")),
                  new DemoItem("Tomato Soup", new BigDecimal("6.00")))),
          new DemoCategory(
              "Mains",
              List.of(
                  new DemoItem("Margherita Pizza", new BigDecimal("12.00")),
                  new DemoItem("Chicken Curry", new BigDecimal("14.50")),
                  new DemoItem("Veggie Burger", new BigDecimal("11.00")))));

  private static final Logger LOG = LoggerFactory.getLogger(DemoMenuSeed.class);

  private final MenuCategories categories;
  private final MenuItems items;

  /**
   * Creates the step.
   *
   * @param categories adds the categories
   * @param items adds the items
   */
  public DemoMenuSeed(MenuCategories categories, MenuItems items) {
    this.categories = categories;
    this.items = items;
  }

  @Override
  @Transactional
  public DemoSeed seed(DemoSeed demo) {
    if (demo.ownerId() == null || demo.locationId() == null) {
      throw new IllegalStateException("The demo menu step ran before the location and user steps");
    }
    StaffMember owner = StaffMember.owner(demo.ownerId());
    if (!categories.list(owner, Optional.of(demo.locationId())).isEmpty()) {
      LOG.info("The demo location already has a menu; keeping it");
      return demo;
    }
    for (DemoCategory category : MENU) {
      MenuCategory saved = categories.create(owner, demo.locationId(), category.name(), "");
      for (DemoItem item : category.items()) {
        items.create(
            owner,
            new ItemDraft(
                saved.getId(),
                demo.locationId(),
                item.name(),
                "",
                item.price(),
                List.of(),
                null,
                KitchenMark.NONE));
      }
    }
    LOG.info("Created the demo menu");
    return demo;
  }

  /**
   * A demo category.
   *
   * @param name the name customers read
   * @param items its items, in menu order
   */
  public record DemoCategory(String name, List<DemoItem> items) {}

  /**
   * A demo item.
   *
   * @param name the name customers read
   * @param price its price
   */
  public record DemoItem(String name, BigDecimal price) {}
}

package dev.manish.dishpatch.menu.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.menu.OrderableMenu;
import dev.manish.dishpatch.menu.domain.Availability;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The cart checks read the storefront's menu, flattened to items by id (KAN-95). */
class OrderableMenuReaderTest {

  private final PublicMenus menus = mock();
  private final OrderableMenuReader reader = new OrderableMenuReader(menus);

  @Test
  void items_carryPricesAvailabilityGroupsAndChoices_fromEveryCategory() {
    UUID location = UUID.randomUUID();
    PublicMenus.Choice hot = new PublicMenus.Choice(UUID.randomUUID(), "Hot", BigDecimal.ONE, true);
    PublicMenus.Group spice =
        new PublicMenus.Group(UUID.randomUUID(), "Spice", 1, Optional.of(1), List.of(hot));
    PublicMenus.Group sides =
        new PublicMenus.Group(UUID.randomUUID(), "Sides", 0, Optional.empty(), List.of());
    PublicMenus.Item curry = item("Curry", Availability.AVAILABLE, List.of(spice, sides));
    PublicMenus.Item samosa = item("Samosa", Availability.SOLD_OUT, List.of());
    when(menus.menu(location))
        .thenReturn(
            new PublicMenus.Menu(
                "1-0",
                List.of(
                    new PublicMenus.Category(
                        UUID.randomUUID(), "Mains", Optional.empty(), List.of(curry)),
                    new PublicMenus.Category(
                        UUID.randomUUID(), "Snacks", Optional.empty(), List.of(samosa)))));

    Map<UUID, OrderableMenu.Item> items = reader.items(location);

    assertThat(items).hasSize(2);
    OrderableMenu.Item orderable = items.get(curry.id());
    assertThat(orderable.name()).isEqualTo("Curry");
    assertThat(orderable.categoryId())
        .isNotNull()
        .isNotEqualTo(items.get(samosa.id()).categoryId());
    assertThat(orderable.price()).isEqualByComparingTo("9.50");
    assertThat(orderable.available()).isTrue();
    assertThat(orderable.groups())
        .extracting(OrderableMenu.Group::name, OrderableMenu.Group::maxChoices)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("Spice", 1),
            org.assertj.core.groups.Tuple.tuple("Sides", null));
    assertThat(orderable.groups().getFirst().choices())
        .containsExactly(new OrderableMenu.Choice(hot.id(), "Hot", BigDecimal.ONE, true));
    assertThat(items.get(samosa.id()).available()).isFalse();
  }

  private static PublicMenus.Item item(
      String name, Availability availability, List<PublicMenus.Group> groups) {
    return new PublicMenus.Item(
        UUID.randomUUID(),
        name,
        Optional.empty(),
        new BigDecimal("9.50"),
        List.of(),
        Optional.empty(),
        availability,
        Optional.empty(),
        groups);
  }
}

package dev.manish.dishpatch.menu.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.menu.OrderableMenu;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The cart checks read the storefront's menu, flattened to items by id (KAN-95). */
class OrderableMenuReaderTest {

  private final PublicMenus menus = mock();
  private final OrderableMenuReader reader = new OrderableMenuReader(menus);

  @Test
  void items_carryPricesAvailabilityGroupsAndChoices_fromEveryCategory() {
    UUID location = UUID.randomUUID();
    PublicMenu.PublicChoice hot =
        new PublicMenu.PublicChoice(UUID.randomUUID(), "Hot", BigDecimal.ONE, true);
    PublicMenu.PublicModifierGroup spice =
        new PublicMenu.PublicModifierGroup(UUID.randomUUID(), "Spice", 1, 1, false, List.of(hot));
    PublicMenu.PublicModifierGroup sides =
        new PublicMenu.PublicModifierGroup(UUID.randomUUID(), "Sides", 0, null, false, List.of());
    UUID mains = UUID.randomUUID();
    UUID snacks = UUID.randomUUID();
    PublicMenu.PublicItem curry = item(mains, "Curry", true, List.of(spice.id(), sides.id()));
    PublicMenu.PublicItem samosa = item(snacks, "Samosa", false, List.of());
    when(menus.read(location))
        .thenReturn(
            new PublicMenus.TaggedMenu(
                new PublicMenu(
                    location,
                    List.of(
                        new PublicMenu.PublicCategory(mains, "Mains", null, List.of(curry)),
                        new PublicMenu.PublicCategory(snacks, "Snacks", null, List.of(samosa))),
                    List.of(spice, sides)),
                "\"1.0.0\""));

    Map<UUID, OrderableMenu.Item> items = reader.items(location);

    assertThat(items).hasSize(2);
    OrderableMenu.Item orderable = items.get(curry.id());
    assertThat(orderable.name()).isEqualTo("Curry");
    assertThat(orderable.categoryId()).isEqualTo(mains);
    assertThat(items.get(samosa.id()).categoryId()).isEqualTo(snacks);
    assertThat(orderable.price()).isEqualByComparingTo("9.50");
    assertThat(orderable.available()).isTrue();
    assertThat(orderable.groups())
        .extracting(OrderableMenu.Group::name, OrderableMenu.Group::maxChoices)
        .containsExactly(tuple("Spice", 1), tuple("Sides", null));
    assertThat(orderable.groups().getFirst().choices())
        .containsExactly(new OrderableMenu.Choice(hot.id(), "Hot", BigDecimal.ONE, true));
    assertThat(items.get(samosa.id()).available()).isFalse();
  }

  private static PublicMenu.PublicItem item(
      UUID categoryId, String name, boolean available, List<UUID> groupIds) {
    return new PublicMenu.PublicItem(
        UUID.randomUUID(),
        categoryId,
        name,
        null,
        new BigDecimal("9.50"),
        List.of(),
        null,
        available,
        available ? null : Instant.parse("2027-03-15T12:00:00Z"),
        groupIds,
        null,
        null);
  }
}

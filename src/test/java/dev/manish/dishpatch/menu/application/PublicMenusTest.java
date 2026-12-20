package dev.manish.dishpatch.menu.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.menu.MenuChanged;
import dev.manish.dishpatch.menu.domain.Availability;
import dev.manish.dishpatch.menu.infrastructure.PublicMenuQueries;
import dev.manish.dishpatch.menu.infrastructure.PublicMenuQueries.CategoryRow;
import dev.manish.dishpatch.menu.infrastructure.PublicMenuQueries.ChoiceRow;
import dev.manish.dishpatch.menu.infrastructure.PublicMenuQueries.GroupRow;
import dev.manish.dishpatch.menu.infrastructure.PublicMenuQueries.ItemRow;
import dev.manish.dishpatch.menu.infrastructure.PublicMenuQueries.Revisions;
import dev.manish.dishpatch.menu.infrastructure.PublicMenuQueries.Search;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PublicMenusTest {

  private static final Instant NOW = Instant.parse("2027-03-15T16:00:00Z");

  private final UUID location = UUID.randomUUID();
  private final UUID mains = UUID.randomUUID();
  private final UUID dal = UUID.randomUUID();
  private final UUID spice = UUID.randomUUID();
  private final PublicMenuQueries queries = mock(PublicMenuQueries.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final PublicMenus menus =
      new PublicMenus(queries, locations, Clock.fixed(NOW, ZoneOffset.UTC));
  private TenantContext.Scope tenant;

  @BeforeEach
  void storedMenu() {
    tenant = TenantContext.open(UUID.randomUUID());
    when(locations.find(location)).thenReturn(Optional.of(mock(LocationProfile.class)));
    when(queries.revisions(location)).thenReturn(new Revisions(3, 1));
    when(queries.categories(location))
        .thenReturn(
            List.of(
                new CategoryRow(mains, "Mains", null),
                new CategoryRow(UUID.randomUUID(), "Empty", "Nothing yet")));
    when(queries.items(location, Optional.empty()))
        .thenReturn(
            List.of(
                item(dal, mains, Availability.SOLD_OUT, NOW.minusSeconds(60)),
                item(UUID.randomUUID(), mains, Availability.HIDDEN, null),
                item(UUID.randomUUID(), UUID.randomUUID(), Availability.AVAILABLE, null),
                item(UUID.randomUUID(), mains, Availability.SOLD_OUT, NOW.plusSeconds(60))));
    when(queries.groups(location)).thenReturn(List.of(new GroupRow(dal, spice, "Spice", 1, 1)));
    when(queries.choices(location))
        .thenReturn(
            List.of(
                new ChoiceRow(spice, UUID.randomUUID(), "Mild", BigDecimal.ZERO, true),
                new ChoiceRow(spice, UUID.randomUUID(), "Hot", BigDecimal.ONE, false)));
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void menu_showsTheVisibleItemsOfTheShownCategories_withTheirChoices() {
    PublicMenus.Menu menu = menus.menu(location);

    assertThat(menu.version()).isEqualTo("3-1");
    assertThat(menu.categories()).hasSize(2);
    PublicMenus.Category first = menu.categories().get(0);
    assertThat(first.description()).isEmpty();
    assertThat(first.items()).hasSize(2);
    PublicMenus.Item back = first.items().get(0);
    assertThat(back.availability()).isEqualTo(Availability.AVAILABLE);
    assertThat(back.soldOutUntil()).isEmpty();
    assertThat(back.modifierGroups())
        .singleElement()
        .satisfies(group -> {
          assertThat(group.maxChoices()).contains(1);
          assertThat(group.choices())
              .extracting(PublicMenus.Choice::available)
              .containsExactly(true, false);
        });
    assertThat(first.items().get(1).availability()).isEqualTo(Availability.SOLD_OUT);
    assertThat(first.items().get(1).soldOutUntil()).contains(NOW.plusSeconds(60));
    assertThat(menu.categories().get(1).items()).isEmpty();
    assertThat(menus.version(location)).isEqualTo("3-1");
  }

  @Test
  void menu_isCachedUntilItsRevisionsMoveOrChangesAreSeen() {
    menus.menu(location);
    menus.menu(location);
    verify(queries, times(1)).categories(location);

    when(queries.revisions(location)).thenReturn(new Revisions(4, 1));
    menus.menu(location);
    verify(queries, times(2)).categories(location);

    menus.menuChanged(MenuChanged.at(location));
    menus.menu(location);
    verify(queries, times(3)).categories(location);

    menus.menuChanged(MenuChanged.at(UUID.randomUUID()));
    menus.menu(location);
    verify(queries, times(3)).categories(location);

    menus.menuChanged(MenuChanged.at(null));
    menus.menu(location);
    verify(queries, times(4)).categories(location);
  }

  @Test
  void changesAtOtherRestaurants_keepTheCache() {
    menus.menu(location);
    try (TenantContext.Scope other = TenantContext.open(UUID.randomUUID())) {
      menus.menuChanged(MenuChanged.at(null));
    }

    menus.menu(location);

    verify(queries, times(1)).categories(location);
  }

  @Test
  void unknownOrArchivedLocation_isNotFound_forTheVersionAndSearch() {
    UUID gone = UUID.randomUUID();
    when(locations.find(gone)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> menus.version(gone))
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(PlatformErrorCode.NOT_FOUND);
    assertThatThrownBy(() -> menus.search(gone, "dal"))
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(PlatformErrorCode.NOT_FOUND);
    verify(queries, never()).revisions(gone);
  }

  @Test
  void search_showsOnlyCategoriesWithMatches() {
    Search search = new Search("dal:*", "Dal");
    when(queries.items(location, Optional.of(search)))
        .thenReturn(List.of(item(dal, mains, Availability.AVAILABLE, null)));

    PublicMenus.Menu found = menus.search(location, " Dal ");

    assertThat(found.categories())
        .singleElement()
        .satisfies(category ->
            assertThat(category.items()).extracting(PublicMenus.Item::id).containsExactly(dal));
    assertThat(menus.search(location, "!&|").categories()).isEmpty();
    verify(queries, never()).items(location, Optional.of(new Search("", "!&|")));
  }

  @Test
  void searchText_becomesPrefixWordsAndTag() {
    assertThat(PublicMenus.searchFor("Mango  LASSI!"))
        .contains(new Search("mango:* & lassi:*", "Mango  LASSI!"));
    assertThat(PublicMenus.searchFor("  ")).isEmpty();
    assertThat(PublicMenus.searchFor("a:b|c")).contains(new Search("abc:*", "a:b|c"));
  }

  private static ItemRow item(UUID id, UUID category, Availability availability, Instant until) {
    return new ItemRow(
        id,
        category,
        "Dal",
        null,
        new BigDecimal("9.50"),
        List.of("vegan"),
        null,
        availability,
        until);
  }
}

package dev.manish.dishpatch.menu.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import dev.manish.dishpatch.menu.application.PublicMenu.PublicCategory;
import dev.manish.dishpatch.menu.application.PublicMenu.PublicChoice;
import dev.manish.dishpatch.menu.application.PublicMenu.PublicItem;
import dev.manish.dishpatch.menu.application.PublicMenuLoader.Snapshot;
import dev.manish.dishpatch.menu.domain.Availability;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.MenuItemLocationOverride;
import dev.manish.dishpatch.menu.domain.ModifierChoiceLocation;
import dev.manish.dishpatch.menu.domain.ModifierGroup;
import dev.manish.dishpatch.menu.domain.OfferedFor;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemLocationOverrideRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuRevisions.Revisions;
import dev.manish.dishpatch.menu.infrastructure.ModifierChoiceLocationRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * How a location's menu is put together from its rows (KAN-86): the location's prices and
 * availability win, hidden and archived rows stay out, and the tag and validity follow sold-out
 * times.
 */
class PublicMenuLoaderTest {

  private static final UUID LOCATION = UUID.randomUUID();
  private static final Instant NOW = Instant.parse("2026-12-21T18:00:00Z");
  private static final Revisions REVISIONS = new Revisions(4, 2);

  private final MenuCategoryRepository categories = mock(MenuCategoryRepository.class);
  private final MenuItemRepository items = mock(MenuItemRepository.class);
  private final MenuItemLocationOverrideRepository overrides =
      mock(MenuItemLocationOverrideRepository.class);
  private final ModifierGroupRepository groups = mock(ModifierGroupRepository.class);
  private final ModifierChoiceLocationRepository choiceLocations =
      mock(ModifierChoiceLocationRepository.class);
  private final PublicMenuLoader loader =
      new PublicMenuLoader(categories, items, overrides, groups, choiceLocations);

  private MenuCategory mains;

  @BeforeEach
  void setUp() {
    mains = saved(MenuCategory.brandWide("Mains", "Hot dishes", 0));
    given(categories.findShownAt(LOCATION)).willReturn(List.of(mains));
    given(overrides.findByLocationId(LOCATION)).willReturn(List.of());
    given(groups.findShownAt(LOCATION)).willReturn(List.of());
    given(choiceLocations.findByLocationId(LOCATION)).willReturn(List.of());
  }

  @Test
  void load_appliesTheLocationsPriceAndAvailability_andLeavesHiddenItemsOut() {
    MenuItem dal = item("Dal", "9.00", 0);
    MenuItem momo = item("Momo", "8.00", 1);
    MenuItem chai = item("Chai", "3.00", 2);
    chai.makeAvailable(Availability.HIDDEN);
    MenuItemLocationOverride dalHere = new MenuItemLocationOverride(dal, LOCATION);
    dalHere.reprice(new BigDecimal("9.50"));
    MenuItemLocationOverride momoHere = new MenuItemLocationOverride(momo, LOCATION);
    momoHere.makeAvailable(Availability.HIDDEN);
    given(items.findShownAt(LOCATION)).willReturn(List.of(dal, momo, chai));
    given(overrides.findByLocationId(LOCATION)).willReturn(List.of(dalHere, momoHere));

    PublicMenu menu = loader.load(LOCATION, REVISIONS, NOW).menu();

    assertThat(menu.categories())
        .singleElement()
        .satisfies(category -> {
          assertThat(category.name()).isEqualTo("Mains");
          assertThat(category.items())
              .extracting(PublicItem::name, PublicItem::price, PublicItem::available)
              .containsExactly(tuple("Dal", new BigDecimal("9.50"), true));
        });
  }

  /** Staff sell what the website hides, and still not what is sold out (KAN-367). */
  @Test
  void load_keepsHiddenItemsOnTheStaffsMenu() {
    MenuItem momo = item("Momo", "8.00", 0);
    MenuItem chai = item("Chai", "3.00", 1);
    chai.makeAvailable(Availability.HIDDEN);
    MenuItem dal = item("Dal", "9.00", 2);
    dal.soldOut();
    given(items.findShownAt(LOCATION)).willReturn(List.of(momo, chai, dal));

    Snapshot built = loader.load(LOCATION, REVISIONS, NOW);

    assertThat(built.menu().categories().getFirst().items())
        .extracting(PublicItem::name)
        .containsExactly("Momo", "Dal");
    assertThat(built.staffMenu().categories().getFirst().items())
        .extracting(PublicItem::name, PublicItem::available)
        .containsExactly(tuple("Momo", true), tuple("Chai", true), tuple("Dal", false));
  }

  @Test
  void load_leavesOutCategoriesWithNothingShown() {
    MenuCategory empty = saved(MenuCategory.forLocation(LOCATION, "Desserts", "", 0));
    given(categories.findShownAt(LOCATION)).willReturn(List.of(mains, empty));
    given(items.findShownAt(LOCATION)).willReturn(List.of(item("Dal", "9.00", 0)));

    assertThat(loader.load(LOCATION, REVISIONS, NOW).menu().categories())
        .extracting(PublicCategory::name)
        .containsExactly("Mains");
  }

  @Test
  void load_offersActiveGroups_withTheLocationsChoiceAvailability() {
    ModifierGroup spice = saved(ModifierGroup.brandWide("Spice"));
    spice.addChoice("Mild", BigDecimal.ZERO);
    spice.addChoice("Hot", new BigDecimal("0.50"));
    spice.addChoice("Gone", BigDecimal.ZERO);
    spice.getChoices().forEach(PublicMenuLoaderTest::saved);
    spice.getChoices().get(2).archive(NOW);
    MenuItem dal = item("Dal", "9.00", 0);
    UUID archivedGroup = UUID.randomUUID();
    dal.offerModifierGroups(List.of(archivedGroup, spice.getId()));
    given(items.findShownAt(LOCATION)).willReturn(List.of(dal));
    given(groups.findShownAt(LOCATION)).willReturn(List.of(spice));
    given(choiceLocations.findByLocationId(LOCATION))
        .willReturn(
            List.of(
                new ModifierChoiceLocation(spice.getChoices().get(1).getId(), LOCATION, false)));

    PublicMenu menu = loader.load(LOCATION, REVISIONS, NOW).menu();

    assertThat(menu.categories().getFirst().items().getFirst().modifierGroupIds())
        .containsExactly(spice.getId());
    assertThat(menu.modifierGroups())
        .singleElement()
        .satisfies(group ->
            assertThat(group.choices())
                .extracting(PublicChoice::name, PublicChoice::priceDelta, PublicChoice::available)
                .containsExactly(
                    tuple("Mild", new BigDecimal("0.00"), true),
                    tuple("Hot", new BigDecimal("0.50"), false)));
  }

  @Test
  void soldOutTime_keepsTheMenuUntilItPasses_andChangesTheTagAfter() {
    Instant back = NOW.plus(Duration.ofHours(1));
    MenuItem dal = item("Dal", "9.00", 0);
    dal.soldOutUntil(back);
    given(items.findShownAt(LOCATION)).willReturn(List.of(dal));

    Snapshot before = loader.load(LOCATION, REVISIONS, NOW);
    Snapshot after = loader.load(LOCATION, REVISIONS, back);

    PublicItem soldOut = before.menu().categories().getFirst().items().getFirst();
    assertThat(soldOut.available()).isFalse();
    assertThat(soldOut.soldOutUntil()).isEqualTo(back);
    assertThat(before.holdsAt(REVISIONS, back.minusMillis(1))).isTrue();
    assertThat(before.holdsAt(REVISIONS, back)).isFalse();
    assertThat(before.holdsAt(new Revisions(4, 3), NOW)).isFalse();
    assertThat(before.tag()).isEqualTo("4.2.0.0");

    PublicItem returned = after.menu().categories().getFirst().items().getFirst();
    assertThat(returned.available()).isTrue();
    assertThat(returned.soldOutUntil()).isNull();
    assertThat(after.tag()).isNotEqualTo(before.tag());
    assertThat(after.holdsAt(REVISIONS, back.plus(Duration.ofDays(365)))).isTrue();
  }

  @Test
  void soldOutTimesWithinOneMillisecond_stillChangeTheTag() {
    Instant first = NOW.plus(Duration.ofHours(1));
    Instant second = first.plusNanos(300_000);
    MenuItem dal = item("Dal", "9.00", 0);
    dal.soldOutUntil(first);
    MenuItem roti = item("Roti", "2.00", 1);
    roti.soldOutUntil(second);
    given(items.findShownAt(LOCATION)).willReturn(List.of(dal, roti));

    Snapshot betweenThem = loader.load(LOCATION, REVISIONS, first);
    Snapshot afterBoth = loader.load(LOCATION, REVISIONS, second);

    assertThat(afterBoth.tag()).isNotEqualTo(betweenThem.tag());
  }

  @Test
  void locationsSoldOutTime_overridesTheItemsOwnAvailability() {
    MenuItem dal = item("Dal", "9.00", 0);
    MenuItemLocationOverride dalHere = new MenuItemLocationOverride(dal, LOCATION);
    Instant back = NOW.plus(Duration.ofMinutes(30));
    dalHere.soldOutUntil(back);
    given(items.findShownAt(LOCATION)).willReturn(List.of(dal));
    given(overrides.findByLocationId(LOCATION)).willReturn(List.of(dalHere));

    Snapshot snapshot = loader.load(LOCATION, REVISIONS, NOW);

    assertThat(snapshot.menu().categories().getFirst().items().getFirst())
        .extracting(PublicItem::available, PublicItem::soldOutUntil, PublicItem::price)
        .containsExactly(false, back, new BigDecimal("9.00"));
    assertThat(snapshot.validUntil()).isEqualTo(back);
  }

  private MenuItem item(String name, String price, int position) {
    return saved(MenuItem.brandWide(mains.getId(), name, "", new BigDecimal(price), position));
  }

  /** Gives a new row the id Hibernate would give it on save. */
  private static <T> T saved(T row) {
    ReflectionTestUtils.setField(row, "id", UUID.randomUUID());
    return row;
  }

  @Test
  void load_putsEachItemOnItsMenus_followingItsCategoryUnlessItChose() {
    MenuCategory trays = saved(MenuCategory.brandWide("Trays", "", 1));
    trays.offerFor(OfferedFor.CATERING);
    given(categories.findShownAt(LOCATION)).willReturn(List.of(mains, trays));
    MenuItem dal = item("Dal", "9.00", 0);
    MenuItem momo = item("Momo", "8.00", 1);
    momo.cater(OfferedFor.BOTH, 10, 200);
    MenuItem tray =
        saved(MenuItem.brandWide(trays.getId(), "Momo tray", "", new BigDecimal("80.00"), 0));
    MenuItem cutlery =
        saved(MenuItem.brandWide(trays.getId(), "Cutlery", "", new BigDecimal("0.50"), 1));
    cutlery.cater(OfferedFor.EVERYDAY, null, null);
    given(items.findShownAt(LOCATION)).willReturn(List.of(dal, momo, tray, cutlery));

    PublicMenuLoader.Snapshot built = loader.load(LOCATION, REVISIONS, NOW);

    assertThat(built.menu().categories().stream().flatMap(c -> c.items().stream()))
        .extracting(PublicItem::name, PublicItem::minQuantity, PublicItem::maxQuantity)
        .containsExactly(
            tuple("Dal", null, null), tuple("Momo", null, null), tuple("Cutlery", null, null));
    assertThat(built.cateringMenu().categories().stream().flatMap(c -> c.items().stream()))
        .extracting(PublicItem::name, PublicItem::minQuantity, PublicItem::maxQuantity)
        .containsExactly(tuple("Momo", 10, 200), tuple("Momo tray", null, null));
  }
}

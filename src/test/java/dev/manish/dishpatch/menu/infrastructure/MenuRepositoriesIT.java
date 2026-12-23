package dev.manish.dishpatch.menu.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.domain.Availability;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.MenuItemLocationOverride;
import dev.manish.dishpatch.menu.domain.ModifierChoice;
import dev.manish.dishpatch.menu.domain.ModifierGroup;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Maps the menu tables against the real schema. Each step runs in its own committed transaction for
 * a bound tenant, as application code does, so deferred constraints are checked at commit.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class MenuRepositoriesIT {

  private static final List<String> TABLES =
      List.of(
          "menu_item_location_overrides",
          "menu_item_modifier_groups",
          "menu_modifier_choices",
          "menu_modifier_groups",
          "menu_items",
          "menu_categories",
          "locations");

  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private MenuItemLocationOverrideRepository overrides;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private LocationRepository locations;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;
  @Autowired private SchemaOwner schemaOwner;

  private JdbcClient jdbc;
  private TwoTenants tenants;
  private UUID locationId;

  @BeforeEach
  void createTenantsAndLocation() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(tenantRepository, "menu-" + UUID.randomUUID().toString().substring(0, 8));
    locationId = inOwner(() -> locations.save(location("main-street")).getId());
  }

  @AfterEach
  void removeTenants() {
    List<UUID> ids = List.of(tenants.owner().getId(), tenants.other().getId());
    for (String table : TABLES) {
      schemaOwner
          .jdbc()
          .sql("delete from %s where tenant_id in (:ids)".formatted(table))
          .param("ids", ids)
          .update();
    }
    schemaOwner.jdbc().sql("delete from tenants where id in (:ids)").param("ids", ids).update();
  }

  @Test
  void save_brandWideAndLocationRows_roundTrip() {
    UUID drinks = inOwner(() -> categories.save(MenuCategory.brandWide("Drinks", "", 0)).getId());
    UUID specials =
        inOwner(() ->
            categories
                .save(MenuCategory.forLocation(locationId, "Specials", "Today only", 0))
                .getId());
    UUID sizeGroup =
        inOwner(() -> {
          ModifierGroup group = ModifierGroup.brandWide("Size");
          group.limitChoices(1, 1);
          group.addChoice("Small", new BigDecimal("0"));
          group.addChoice("Large", new BigDecimal("1.50"));
          return groups.save(group).getId();
        });
    UUID cola =
        inOwner(() -> {
          MenuItem item = MenuItem.brandWide(drinks, "Cola", "", new BigDecimal("2.50"), 0);
          item.tag(List.of("soda", "cold"));
          item.showImage("https://images.test/cola.png");
          item.offerModifierGroups(List.of(sizeGroup));
          return items.save(item).getId();
        });
    UUID soup =
        inOwner(() ->
            items
                .save(
                    MenuItem.forLocation(
                        specials, locationId, "Soup", "Hot", new BigDecimal("6"), 0))
                .getId());

    MenuItem foundCola = inOwner(() -> items.findById(cola).orElseThrow());
    assertThat(foundCola.getId().version()).isEqualTo(7);
    assertThat(foundCola.getLocationId()).isEmpty();
    assertThat(foundCola.getPrice()).isEqualByComparingTo("2.50");
    assertThat(foundCola.getTags()).containsExactly("soda", "cold");
    assertThat(foundCola.getImageUrl()).contains("https://images.test/cola.png");
    assertThat(foundCola.getAvailability()).isEqualTo(Availability.AVAILABLE);
    assertThat(inOwner(() -> items.findById(cola).orElseThrow().getModifierGroupIds()))
        .containsExactly(sizeGroup);
    assertThat(inOwner(() -> items.findById(soup).orElseThrow().getLocationId()))
        .contains(locationId);
    assertThat(inOwner(() -> categories.findById(specials).orElseThrow().getDescription()))
        .contains("Today only");
    List<String> choiceNames =
        inOwner(() ->
            groups.findById(sizeGroup).orElseThrow().getChoices().stream()
                .map(ModifierChoice::getName)
                .toList());
    assertThat(choiceNames).containsExactly("Small", "Large");
  }

  @Test
  void override_changesPriceAndAvailabilityForOneLocation() {
    UUID drinks = inOwner(() -> categories.save(MenuCategory.brandWide("Drinks", "", 0)).getId());
    UUID cola =
        inOwner(() ->
            items.save(MenuItem.brandWide(drinks, "Cola", "", new BigDecimal("2.50"), 0)).getId());
    Instant until = Instant.parse("2027-01-01T05:00:00Z");

    inOwner(() -> {
      MenuItemLocationOverride override =
          new MenuItemLocationOverride(items.findById(cola).orElseThrow(), locationId);
      override.reprice(new BigDecimal("2.75"));
      override.soldOutUntil(until);
      return overrides.save(override);
    });

    MenuItemLocationOverride found =
        inOwner(() -> overrides.findByItemIdAndLocationId(cola, locationId).orElseThrow());
    assertThat(found.getPrice())
        .hasValueSatisfying(p -> assertThat(p).isEqualByComparingTo("2.75"));
    assertThat(found.getAvailability()).contains(Availability.SOLD_OUT);
    assertThat(found.getSoldOutUntil()).contains(until);

    inOwner(() -> {
      overrides.delete(overrides.findByItemIdAndLocationId(cola, locationId).orElseThrow());
      return null;
    });
    assertThat(inOwner(() -> overrides.findByItemIdAndLocationId(cola, locationId))).isEmpty();
  }

  @Test
  void reorder_swappingPositionsInOneTransaction_commits() {
    UUID first = inOwner(() -> categories.save(MenuCategory.brandWide("Mains", "", 0)).getId());
    UUID second = inOwner(() -> categories.save(MenuCategory.brandWide("Sides", "", 1)).getId());

    inOwner(() -> {
      categories.findById(first).orElseThrow().moveTo(1);
      categories.findById(second).orElseThrow().moveTo(0);
      return null;
    });

    assertThat(inOwner(() -> categories.findById(first).orElseThrow().getSortOrder())).contains(1);
    assertThat(inOwner(() -> categories.findById(second).orElseThrow().getSortOrder())).contains(0);
  }

  @Test
  void samePosition_twiceForOneParent_isRefusedAtCommit() {
    inOwner(() -> categories.save(MenuCategory.brandWide("Mains", "", 0)));

    assertThatThrownBy(() -> inOwner(() -> categories.save(MenuCategory.brandWide("Sides", "", 0))))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void samePosition_atAnotherLocationOrBrandWide_isAllowed() {
    inOwner(() -> categories.save(MenuCategory.brandWide("Mains", "", 0)));
    inOwner(() -> categories.save(MenuCategory.forLocation(locationId, "Specials", "", 0)));

    assertThat(count("menu_categories")).isEqualTo(2);
  }

  @Test
  void archive_freesThePositionForNewRow() {
    UUID mains = inOwner(() -> categories.save(MenuCategory.brandWide("Mains", "", 0)).getId());

    inOwner(() -> {
      categories.findById(mains).orElseThrow().archive(Instant.now());
      return categories.save(MenuCategory.brandWide("Sides", "", 0));
    });

    MenuCategory archived = inOwner(() -> categories.findById(mains).orElseThrow());
    assertThat(archived.isArchived()).isTrue();
    assertThat(archived.getSortOrder()).isEmpty();
  }

  @Test
  void otherTenant_cannotReadTheRows() {
    UUID drinks = inOwner(() -> categories.save(MenuCategory.brandWide("Drinks", "", 0)).getId());

    assertThat(TwoTenants.as(tenants.other(), () -> categories.findById(drinks))).isEmpty();
  }

  @Test
  void otherTenantsLocation_cannotBeReferenced() {
    assertThatThrownBy(() ->
            TwoTenants.as(
                tenants.other(),
                () ->
                    transaction.execute(status ->
                        categories.save(MenuCategory.forLocation(locationId, "Specials", "", 0)))))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  private static Location location(String slug) {
    return new Location(
        slug,
        "Main Street",
        new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
        "+12125550123",
        ZoneId.of("America/New_York"),
        Currency.getInstance("USD"),
        "MS-");
  }

  private <T> T inOwner(Supplier<T> work) {
    return TwoTenants.as(tenants.owner(), () -> transaction.execute(status -> work.get()));
  }

  private int count(String table) {
    return jdbc.sql("select count(*) from %s where tenant_id = :id".formatted(table))
        .param("id", tenants.owner().getId())
        .query(Integer.class)
        .single();
  }
}

package dev.manish.dishpatch.menu.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.application.PublicMenu.PublicItem;
import dev.manish.dishpatch.menu.domain.Availability;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.MenuItemLocationOverride;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemLocationOverrideRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.ScenarioColumns;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.aggregator.ArgumentsAccessor;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The golden public menu scenarios (KAN-91): which items a location shows, at what price and
 * availability, for shared items with location overrides and for items of one location.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class PublicMenuScenarioIT {

  private static final String ROWS = "/scenarios/menu/public-menu.csv";
  private static final List<String> TABLES =
      List.of("menu_item_location_overrides", "menu_items", "menu_categories", "locations");

  @Autowired private PublicMenus menus;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private MenuItemLocationOverrideRepository overrides;
  @Autowired private LocationRepository locations;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;
  @Autowired private Clock clock;

  private TwoTenants tenants;

  @AfterEach
  void removeTenants() {
    if (tenants == null) {
      return;
    }
    JdbcClient jdbc = JdbcClient.create(dataSource);
    List<UUID> ids = List.of(tenants.owner().getId(), tenants.other().getId());
    for (String table : TABLES) {
      jdbc.sql("delete from %s where tenant_id in (:ids)".formatted(table))
          .param("ids", ids)
          .update();
    }
    jdbc.sql("delete from tenants where id in (:ids)").param("ids", ids).update();
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = ROWS, numLinesToSkip = 1)
  void publicMenu(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(ROWS);
    tenants = TwoTenants.create(tenantRepository, "scen-%s".formatted(UUID.randomUUID()));
    UUID locationA = inOwner(() -> locations.save(location("a")).getId());
    UUID locationB = inOwner(() -> locations.save(location("b")).getId());
    Instant now = clock.instant();
    inOwner(() -> {
      UUID category = categories.save(MenuCategory.brandWide("Mains", "", 0)).getId();
      BigDecimal price = new BigDecimal(columns.get(row, "item_price"));
      MenuItem item =
          "brand".equals(columns.get(row, "item_scope"))
              ? MenuItem.brandWide(category, "Dish", "", price, 0)
              : MenuItem.forLocation(category, locationA, "Dish", "", price, 0);
      availability(
          Availability.valueOf(columns.get(row, "item_availability")),
          minutes(columns, row, "item_sold_out_minutes", now),
          item::makeAvailable,
          item::soldOutUntil,
          item::soldOut);
      item = items.saveAndFlush(item);
      Optional<String> overridePrice = columns.find(row, "override_price");
      Optional<String> overrideAvailability = columns.find(row, "override_availability");
      if (overridePrice.isPresent() || overrideAvailability.isPresent()) {
        MenuItemLocationOverride override = new MenuItemLocationOverride(item, locationA);
        overridePrice.map(BigDecimal::new).ifPresent(override::reprice);
        overrideAvailability.ifPresent(value ->
            availability(
                Availability.valueOf(value),
                minutes(columns, row, "override_sold_out_minutes", now),
                override::makeAvailable,
                override::soldOutUntil,
                override::soldOut));
        overrides.saveAndFlush(override);
      }
      return item.getId();
    });

    check(columns, row, locationA, "a");
    check(columns, row, locationB, "b");
  }

  private void check(ScenarioColumns columns, ArgumentsAccessor row, UUID location, String at) {
    List<PublicItem> shown =
        TwoTenants.as(
            tenants.owner(),
            () ->
                menus.read(location).menu().categories().stream()
                    .flatMap(category -> category.items().stream())
                    .toList());
    String label = "shown at %s".formatted(at);
    if (!Boolean.parseBoolean(columns.get(row, "shown_at_%s".formatted(at)))) {
      assertThat(shown).as(label).isEmpty();
      return;
    }
    Availability expected =
        Availability.valueOf(columns.get(row, "availability_at_%s".formatted(at)));
    assertThat(shown)
        .as(label)
        .singleElement()
        .satisfies(item -> {
          assertThat(item.price())
              .isEqualByComparingTo(columns.get(row, "price_at_%s".formatted(at)));
          // The menu shows a sold-out item as not available, never a hidden one.
          assertThat(item.available()).isEqualTo(expected == Availability.AVAILABLE);
          if (expected == Availability.AVAILABLE) {
            assertThat(item.soldOutUntil()).isNull();
          }
        });
  }

  private static Optional<Instant> minutes(
      ScenarioColumns columns, ArgumentsAccessor row, String column, Instant now) {
    return columns
        .find(row, column)
        .map(value -> now.plus(Duration.ofMinutes(Long.parseLong(value))));
  }

  private static void availability(
      Availability availability,
      Optional<Instant> soldOutUntil,
      Consumer<Availability> make,
      Consumer<Instant> until,
      Runnable soldOut) {
    if (availability != Availability.SOLD_OUT) {
      make.accept(availability);
    } else if (soldOutUntil.isPresent()) {
      until.accept(soldOutUntil.get());
    } else {
      soldOut.run();
    }
  }

  private static Location location(String slug) {
    return new Location(
        slug,
        "Location %s".formatted(slug),
        new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
        "+12125550123",
        ZoneId.of("America/New_York"),
        Currency.getInstance("USD"),
        "%s-".formatted(slug.toUpperCase(Locale.ROOT)));
  }

  private <T> T inOwner(Supplier<T> work) {
    return TwoTenants.as(tenants.owner(), () -> transaction.execute(status -> work.get()));
  }
}

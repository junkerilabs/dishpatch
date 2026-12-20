package dev.manish.dishpatch.menu.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.MenuChanged;
import dev.manish.dishpatch.menu.application.MenuItems.ItemChanges;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.ModifierGroup;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.menu.infrastructure.PublicMenuQueries;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import javax.sql.DataSource;
import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.dsproxy.listener.ChainListener;
import net.ttddyy.dsproxy.listener.QueryExecutionListener;
import net.ttddyy.dsproxy.support.ProxyDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The public menu against the real schema (KAN-86): a menu of any size is read in the same number
 * of statements, the other restaurant's rows never show, and search reads from its indexes.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class PublicMenusIT {

  /** The revisions, categories, items, item groups and choices, besides any session setup. */
  private static final int STATEMENTS_PER_MENU = 5;

  private static final List<String> TABLES =
      List.of(
          "menu_revisions",
          "menu_item_modifier_groups",
          "menu_modifier_choices",
          "menu_modifier_groups",
          "menu_items",
          "menu_categories",
          "locations");

  @Autowired private PublicMenus menus;
  @Autowired private PublicMenuQueries queries;
  @Autowired private LocationProfiles locationProfiles;
  @Autowired private Clock clock;
  @Autowired private MenuItems menuItems;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private LocationRepository locations;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;
  @Autowired private JdbcTemplate jdbcTemplate;

  private TwoTenants tenants;
  private UUID locationId;
  private int dishes;

  @BeforeEach
  void createTenantsAndLocation() {
    tenants =
        TwoTenants.create(
            tenantRepository, "pmenu-" + UUID.randomUUID().toString().substring(0, 8));
    locationId = inOwner(() -> locations.save(location()).getId());
  }

  @AfterEach
  void removeTenants() {
    JdbcClient jdbc = JdbcClient.create(dataSource);
    List<UUID> ids = List.of(tenants.owner().getId(), tenants.other().getId());
    for (String table : TABLES) {
      jdbc.sql("delete from " + table + " where tenant_id in (:ids)").param("ids", ids).update();
    }
    jdbc.sql("delete from tenants where id in (:ids)").param("ids", ids).update();
  }

  @Test
  void menusOfAnySize_takeTheSameNumberOfStatements() {
    addCategory(2);
    int small = statements(() -> menus.menu(locationId).categories().size());

    addCategory(30);
    addCategory(30);
    AtomicInteger shown = new AtomicInteger();
    int large =
        statements(() -> {
          shown.set(
              menus.menu(locationId).categories().stream().mapToInt(c -> c.items().size()).sum());
          return shown.get();
        });

    assertThat(small).isBetween(STATEMENTS_PER_MENU, STATEMENTS_PER_MENU + 2);
    assertThat(large).isEqualTo(small);
    assertThat(shown).hasValue(62);
    assertThat(
            inOwner(() ->
                menus
                    .menu(locationId)
                    .categories()
                    .getFirst()
                    .items()
                    .getFirst()
                    .modifierGroups()
                    .getFirst()
                    .choices()))
        .hasSize(2);
  }

  @Test
  void otherRestaurantsRows_neverShow_andSearchFindsByNameOrTag() {
    addCategory(3);
    TwoTenants.as(
        tenants.other(),
        () ->
            transaction.execute(status -> {
              MenuCategory theirs = categories.save(MenuCategory.brandWide("Theirs", "", 0));
              return items.save(
                  MenuItem.brandWide(theirs.getId(), "Dish theirs", "", BigDecimal.ONE, 0));
            }));

    List<String> all =
        inOwner(() ->
            menus.menu(locationId).categories().stream()
                .flatMap(c -> c.items().stream())
                .map(PublicMenus.Item::name)
                .toList());
    List<String> found =
        inOwner(() ->
            menus.search(locationId, "dish 1").categories().stream()
                .flatMap(c -> c.items().stream())
                .map(PublicMenus.Item::name)
                .toList());
    List<String> tagged =
        inOwner(() ->
            menus.search(locationId, "spicy").categories().stream()
                .flatMap(c -> c.items().stream())
                .map(PublicMenus.Item::name)
                .toList());

    assertThat(all).hasSize(3).noneMatch(name -> name.contains("theirs"));
    assertThat(found).containsExactly("Dish 1");
    assertThat(tagged).hasSize(3);
  }

  @Test
  void aChangeMadeThroughOneInstance_isServedByAnother() {
    addCategory(1);
    // A second instance hears no events from this one, as on another server.
    PublicMenus otherServer = new PublicMenus(queries, locationProfiles, clock);
    PublicMenus.Item before = firstItem(otherServer);
    MenuItem stored = inOwner(() -> items.findById(before.id()).orElseThrow());

    inOwner(() ->
        menuItems.update(
            StaffMember.owner(UUID.randomUUID()),
            stored.getId(),
            IfMatch.require(IfMatch.etag(stored.getVersion()).formattedTag()),
            new ItemChanges(
                Optional.empty(),
                Optional.empty(),
                Optional.of(new BigDecimal("12.25")),
                Optional.empty(),
                Optional.empty())));

    assertThat(before.price()).isEqualByComparingTo("9.50");
    assertThat(firstItem(otherServer).price()).isEqualByComparingTo("12.25");
    assertThat(firstItem(menus).price()).isEqualByComparingTo("12.25");
  }

  private PublicMenus.Item firstItem(PublicMenus server) {
    return inOwner(() -> server.menu(locationId).categories().getFirst().items().getFirst());
  }

  @Test
  void search_readsFromTheNameAndTagIndexes() {
    List<String> plan =
        transaction.execute(status -> {
          jdbcTemplate.execute("SET LOCAL enable_seqscan = off");
          return jdbcTemplate.queryForList(
              "EXPLAIN SELECT id FROM menu_items WHERE to_tsvector('simple', name)"
                  + " @@ to_tsquery('simple', 'dal:*') OR tags @> ARRAY['vegan']::text[]",
              String.class);
        });

    assertThat(String.join("\n", plan))
        .contains("ix_menu_items_name_search")
        .contains("ix_menu_items_tags");
  }

  private void addCategory(int dishCount) {
    inOwner(() -> {
      ModifierGroup spice = ModifierGroup.brandWide("Spice " + UUID.randomUUID());
      spice.limitChoices(1, 1);
      spice.addChoice("Mild", BigDecimal.ZERO);
      spice.addChoice("Hot", BigDecimal.ONE);
      UUID groupId = groups.save(spice).getId();
      int position =
          (int) categories.findByLocationIdIsNullOrderBySortOrderAscNameAsc().stream().count();
      UUID category =
          categories.save(MenuCategory.brandWide("Category " + position, "", position)).getId();
      for (int i = 0; i < dishCount; i++) {
        dishes++;
        MenuItem item =
            MenuItem.brandWide(category, "Dish " + dishes, "", new BigDecimal("9.50"), i);
        item.tag(List.of("spicy"));
        item.offerModifierGroups(List.of(groupId));
        items.save(item);
      }
      return category;
    });
  }

  private int statements(Supplier<Integer> read) {
    ChainListener chain = ((ProxyDataSource) dataSource).getProxyConfig().getQueryListener();
    Thread reader = Thread.currentThread();
    AtomicInteger count = new AtomicInteger();
    QueryExecutionListener counter =
        new QueryExecutionListener() {
          @Override
          public void beforeQuery(ExecutionInfo execution, List<QueryInfo> queries) {
            // Counted after the statement ran.
          }

          @Override
          public void afterQuery(ExecutionInfo execution, List<QueryInfo> queries) {
            if (Thread.currentThread() == reader) {
              count.addAndGet(queries.size());
            }
          }
        };
    // Menu rows saved straight through the repositories raise no revision, so the cached menu
    // is dropped as a change through the menu services would drop it.
    TwoTenants.as(
        tenants.owner(),
        () -> {
          menus.menuChanged(MenuChanged.at(null));
          return null;
        });
    chain.addListener(counter);
    try {
      TwoTenants.as(tenants.owner(), read);
    } finally {
      chain.getListeners().remove(counter);
    }
    return count.get();
  }

  private static Location location() {
    return new Location(
        "main-street",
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
}

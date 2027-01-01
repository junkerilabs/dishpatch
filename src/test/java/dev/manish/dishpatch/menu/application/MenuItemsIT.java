package dev.manish.dishpatch.menu.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.KitchenMark;
import dev.manish.dishpatch.menu.application.MenuItems.ItemChanges;
import dev.manish.dishpatch.menu.application.MenuItems.ItemDraft;
import dev.manish.dishpatch.menu.application.MenuItems.LocationSettings;
import dev.manish.dishpatch.menu.domain.Availability;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.MenuItemLocationOverride;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Owners and managers manage menu items against the real schema (KAN-88): positions, prices,
 * availability, each location's own settings for shared items, and who may change what (BR-007).
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class MenuItemsIT {

  private static final BigDecimal PRICE = new BigDecimal("9.50");

  @Autowired private MenuItems items;
  @Autowired private MenuCategories categories;
  @Autowired private LocationRepository locations;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private DataSource dataSource;

  private TwoTenants tenants;
  private StaffMember owner;
  private UUID main;
  private UUID shared;

  @BeforeEach
  void setUp() {
    tenants = TwoTenants.create(tenantRepository, "menu-items-%s".formatted(UUID.randomUUID()));
    owner = StaffMember.owner(UUID.randomUUID());
    main = saveLocation(tenants.owner());
    shared = as(() -> categories.create(owner, null, "Mains", "")).getId();
  }

  @Test
  void create_appendsItems_withTagsImageAndScaledPrice() {
    MenuItem first = create(owner, shared, null, "Dal");
    MenuItem second =
        as(() ->
            items.create(
                owner,
                new ItemDraft(
                    shared,
                    null,
                    "Momo",
                    "Steamed",
                    new BigDecimal("12.5"),
                    List.of("spicy", "vegan"),
                    "https://img.example/momo.jpg",
                    KitchenMark.NONE)));

    assertThat(first.getSortOrder()).contains(0);
    assertThat(second.getSortOrder()).contains(1);
    assertThat(second.getPrice()).isEqualByComparingTo("12.50");
    assertThat(second.getPrice().scale()).isEqualTo(2);
    assertThat(second.getTags()).containsExactly("spicy", "vegan");
    assertThat(second.getImageUrl()).contains("https://img.example/momo.jpg");
  }

  @Test
  void concurrentCreates_ofSharedAndLocationItems_inOneCategory_getTheirOwnPositions()
      throws Exception {
    CyclicBarrier start = new CyclicBarrier(2);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      List<Future<MenuItem>> created = new ArrayList<>();
      for (UUID location : Arrays.asList(null, main)) {
        created.add(
            pool.submit(() -> {
              start.await(10, TimeUnit.SECONDS);
              return create(owner, shared, location, "Dal");
            }));
      }
      Set<Integer> positions = new HashSet<>();
      for (Future<MenuItem> item : created) {
        positions.add(item.get(30, TimeUnit.SECONDS).getSortOrder().orElseThrow());
      }

      assertThat(positions).containsExactlyInAnyOrder(0, 1);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void create_locationItemInAnotherLocationsCategory_orInAnArchivedOne_isRefused() {
    UUID airport = saveLocation(tenants.owner(), "airport");
    MenuCategory airportCategory = as(() -> categories.create(owner, airport, "Airport", ""));
    MenuCategory archived = as(() -> categories.create(owner, null, "Old", ""));
    as(() -> categories.archive(owner, archived.getId(), ifMatch(archived.getVersion())));

    assertCode(
        () -> create(owner, airportCategory.getId(), main, "Dal"),
        MenuErrorCode.ITEM_LOCATION_MISMATCH);
    assertCode(
        () -> create(owner, airportCategory.getId(), null, "Dal"),
        MenuErrorCode.ITEM_LOCATION_MISMATCH);
    assertCode(() -> create(owner, archived.getId(), null, "Dal"), MenuErrorCode.CATEGORY_ARCHIVED);
  }

  @Test
  void archivedLocationsMenu_cannotBeChanged_butCanBeRead() {
    UUID closed = saveLocation(tenants.owner(), "closed");
    MenuCategory category = as(() -> categories.create(owner, closed, "Specials", ""));
    final MenuItem item = create(owner, category.getId(), closed, "Dal");
    TestLocations.archive(JdbcClient.create(dataSource), closed);

    assertCode(() -> create(owner, shared, closed, "Momo"), PlatformErrorCode.NOT_FOUND);
    assertCode(
        () -> as(() -> categories.create(owner, closed, "More", "")), PlatformErrorCode.NOT_FOUND);
    assertCode(
        () -> as(() -> items.archive(owner, item.getId(), ifMatch(item.getVersion()))),
        PlatformErrorCode.NOT_FOUND);
    assertCode(
        () ->
            as(() ->
                items.setLocationSettings(
                    owner,
                    create(owner, shared, null, "Chai").getId(),
                    closed,
                    new LocationSettings(new BigDecimal("1.00"), null, null))),
        PlatformErrorCode.NOT_FOUND);
    assertThat(as(() -> categories.list(owner, Optional.of(closed)))).isNotEmpty();
  }

  @Test
  void update_changesOnlyWhatIsSent() {
    MenuItem item = create(owner, shared, null, "Dal");

    MenuItem changed =
        as(() ->
            items.update(
                owner,
                item.getId(),
                ifMatch(item.getVersion()),
                new ItemChanges(
                    Optional.empty(),
                    Optional.of("Lentils"),
                    Optional.of(new BigDecimal("10")),
                    Optional.of(List.of("mild")),
                    Optional.empty(),
                    UnaryOperator.identity())));

    assertThat(changed.getName()).isEqualTo("Dal");
    assertThat(changed.getDescription()).contains("Lentils");
    assertThat(changed.getPrice()).isEqualByComparingTo("10.00");
    assertThat(changed.getTags()).containsExactly("mild");
  }

  @Test
  void setAvailability_soldOutUntilLater_andRefusesTimesThatMakeNoSense() {
    MenuItem item = create(owner, shared, null, "Dal");
    Instant later = Instant.now().plus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS);

    MenuItem soldOut =
        as(() ->
            items.setAvailability(
                owner, item.getId(), ifMatch(item.getVersion()), Availability.SOLD_OUT, later));

    assertThat(soldOut.getAvailability()).isEqualTo(Availability.SOLD_OUT);
    assertThat(soldOut.getSoldOutUntil()).contains(later);
    assertCode(
        () ->
            items.setAvailability(
                owner, item.getId(), ifMatch(soldOut.getVersion()), Availability.HIDDEN, later),
        MenuErrorCode.INVALID_AVAILABILITY);
    assertCode(
        () ->
            items.setAvailability(
                owner,
                item.getId(),
                ifMatch(soldOut.getVersion()),
                Availability.SOLD_OUT,
                Instant.now().minusSeconds(60)),
        MenuErrorCode.INVALID_AVAILABILITY);

    MenuItem back =
        as(() ->
            items.setAvailability(
                owner, item.getId(), ifMatch(soldOut.getVersion()), Availability.AVAILABLE, null));
    assertThat(back.getSoldOutUntil()).isEmpty();
  }

  @Test
  void archiveRestoreAndReorder_keepPositionsWithoutGaps() {
    MenuItem a = create(owner, shared, null, "A");
    final MenuItem b = create(owner, shared, null, "B");
    final MenuItem c = create(owner, shared, null, "C");

    MenuItem archived = as(() -> items.archive(owner, a.getId(), ifMatch(a.getVersion())));
    assertThat(positions()).containsExactly("B:0", "C:1", "A:-");

    as(() -> items.restore(owner, a.getId(), ifMatch(archived.getVersion())));
    assertThat(positions()).containsExactly("B:0", "C:1", "A:2");

    as(() -> {
      items.reorder(owner, shared, List.of(a.getId(), c.getId(), b.getId()));
      return null;
    });
    assertThat(positions()).containsExactly("A:0", "C:1", "B:2");
    assertCode(
        () -> items.reorder(owner, shared, List.of(a.getId())), MenuErrorCode.ITEM_ORDER_MISMATCH);
  }

  @Test
  void locationSettings_overrideSharedItem_andCanBeCleared() {
    MenuItem item = create(owner, shared, null, "Dal");
    Instant later = Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS);

    MenuItemLocationOverride settings =
        as(() ->
            items.setLocationSettings(
                owner,
                item.getId(),
                main,
                new LocationSettings(new BigDecimal("11"), Availability.SOLD_OUT, later)));

    assertThat(settings.getPrice())
        .hasValueSatisfying(p -> assertThat(p).isEqualByComparingTo("11"));
    assertThat(settings.getSoldOutUntil()).contains(later);

    MenuItemLocationOverride replaced =
        as(() ->
            items.setLocationSettings(
                owner, item.getId(), main, new LocationSettings(null, Availability.HIDDEN, null)));
    assertThat(replaced.getPrice()).isEmpty();
    assertThat(replaced.getAvailability()).contains(Availability.HIDDEN);
    assertThat(as(() -> items.locationSettings(owner, item.getId()))).hasSize(1);

    as(() -> {
      items.clearLocationSettings(owner, item.getId(), main);
      items.clearLocationSettings(owner, item.getId(), main);
      return null;
    });
    assertThat(as(() -> items.locationSettings(owner, item.getId()))).isEmpty();
  }

  @Test
  void locationSettings_forLocationsOwnItem_isRefused() {
    MenuItem own = create(owner, shared, main, "Local special");

    assertCode(
        () ->
            items.setLocationSettings(
                owner, own.getId(), main, new LocationSettings(PRICE, null, null)),
        MenuErrorCode.ITEM_NOT_SHARED);
  }

  @Test
  void manager_changesOwnItemsAndOwnLocationSettings_only() {
    UUID airport = saveLocation(tenants.owner(), "airport");
    StaffMember manager = StaffMember.at(UUID.randomUUID(), Set.of(main));
    MenuItem sharedItem = create(owner, shared, null, "Dal");
    final MenuItem airportItem = create(owner, shared, airport, "Airport special");

    MenuItem own = create(manager, shared, main, "Main special");
    as(() ->
        items.setLocationSettings(
            manager, sharedItem.getId(), main, new LocationSettings(PRICE, null, null)));
    as(() ->
        items.setLocationSettings(
            owner, sharedItem.getId(), airport, new LocationSettings(PRICE, null, null)));

    assertThat(own.getLocationId()).contains(main);
    assertThat(as(() -> items.list(manager, shared)))
        .extracting(MenuItem::getName)
        .containsExactly("Dal", "Main special");
    assertThat(as(() -> items.locationSettings(manager, sharedItem.getId())))
        .extracting(MenuItemLocationOverride::getLocationId)
        .containsExactly(main);
    assertCode(() -> create(manager, shared, null, "Mine"), LocationScopeErrorCode.OWNERS_ONLY);
    assertCode(
        () -> items.archive(manager, sharedItem.getId(), ifMatch(sharedItem.getVersion())),
        LocationScopeErrorCode.OWNERS_ONLY);
    assertCode(
        () -> items.archive(manager, airportItem.getId(), ifMatch(airportItem.getVersion())),
        LocationScopeErrorCode.LOCATION_NOT_ASSIGNED);
    assertCode(
        () ->
            items.setLocationSettings(
                manager, sharedItem.getId(), airport, new LocationSettings(PRICE, null, null)),
        LocationScopeErrorCode.LOCATION_NOT_ASSIGNED);
    assertCode(() -> items.reorder(manager, shared, List.of()), LocationScopeErrorCode.OWNERS_ONLY);
  }

  @Test
  void priceChanges_areAudited_andOtherChangesAreNot() {
    MenuItem dal = create(owner, shared, null, "Dal");
    MenuItem renamed =
        as(() ->
            items.update(owner, dal.getId(), ifMatch(dal.getVersion()), change("Dal fry", null)));
    as(() ->
        items.update(owner, dal.getId(), ifMatch(renamed.getVersion()), change(null, "11.00")));
    for (BigDecimal price : Arrays.asList(new BigDecimal("8.00"), new BigDecimal("8.0"))) {
      as(() ->
          items.setLocationSettings(
              owner, dal.getId(), main, new LocationSettings(price, null, null)));
    }
    as(() -> {
      items.clearLocationSettings(owner, dal.getId(), main);
      return null;
    });

    assertThat(
            JdbcClient.create(dataSource)
                .sql(
                    """
                    select detail from audit_events
                    where tenant_id = ? and action = 'MENU_PRICE_CHANGED' and target_id = ?
                      and actor_id = ?
                    order by created_at, id
                    """)
                .params(tenants.owner().getId(), dal.getId().toString(), owner.userId())
                .query(String.class)
                .list())
        .containsExactly(
            "Dal fry. Price: 9.5 to 11",
            "Dal fry at location %s. Price: none to 8".formatted(main),
            "Dal fry at location %s. Price: 8 to none".formatted(main));
  }

  @Test
  void otherTenantsItemOrCategory_isNotFound() {
    UUID otherCategory =
        TwoTenants.as(tenants.other(), () -> categories.create(owner, null, "Theirs", "")).getId();

    assertCode(() -> create(owner, otherCategory, null, "X"), PlatformErrorCode.NOT_FOUND);
    assertCode(() -> items.list(owner, UUID.randomUUID()), PlatformErrorCode.NOT_FOUND);
    assertCode(() -> items.locationSettings(owner, UUID.randomUUID()), PlatformErrorCode.NOT_FOUND);
  }

  @Test
  void create_atTheCap_isRefused() {
    UUID tenantId = tenants.owner().getId();
    // Fill the brand-wide part to one below the cap without going through the service each time.
    JdbcClient.create(dataSource)
        .sql(
            """
            insert into menu_items (id, tenant_id, category_id, location_id, name, price, sort_order)
            select gen_random_uuid(), ?, ?, null, 'Item ' || g, 1.00, g + 100000
            from generate_series(1, ?) g
            """)
        .params(tenantId, shared, MenuLimits.MAX_ITEMS - 1)
        .update();

    create(owner, shared, null, "Last one");
    assertThatThrownBy(() -> create(owner, shared, null, "One too many"))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(MenuErrorCode.MENU_LIMIT_REACHED));
    // The location's own part has its own room.
    assertThat(create(owner, shared, main, "Local special").getName()).isEqualTo("Local special");
  }

  private MenuItem create(StaffMember staff, UUID category, UUID location, String name) {
    return as(() ->
        items.create(
            staff,
            new ItemDraft(category, location, name, "", PRICE, List.of(), null, KitchenMark.NONE)));
  }

  private static ItemChanges change(String name, String price) {
    return new ItemChanges(
        Optional.ofNullable(name),
        Optional.empty(),
        Optional.ofNullable(price).map(BigDecimal::new),
        Optional.empty(),
        Optional.empty(),
        UnaryOperator.identity());
  }

  private List<String> positions() {
    return as(() -> items.list(owner, shared)).stream()
        .map(i -> "%s:%s".formatted(i.getName(), i.getSortOrder().map(String::valueOf).orElse("-")))
        .toList();
  }

  private void assertCode(Runnable call, ErrorCode code) {
    assertThatThrownBy(() ->
            as(() -> {
              call.run();
              return null;
            }))
        .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  private static IfMatch ifMatch(long version) {
    return IfMatch.require(IfMatch.etag(version).formattedTag());
  }

  private UUID saveLocation(Tenant tenant) {
    return saveLocation(tenant, "main");
  }

  private UUID saveLocation(Tenant tenant, String slug) {
    return TwoTenants.as(
        tenant,
        () ->
            locations
                .save(
                    new Location(
                        slug,
                        "Main Street",
                        new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
                        "+12125550123",
                        ZoneId.of("America/New_York"),
                        Currency.getInstance("USD"),
                        "MS-"))
                .getId());
  }

  private <T> T as(Supplier<T> work) {
    return TwoTenants.as(tenants.owner(), work);
  }
}

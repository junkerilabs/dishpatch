package dev.manish.dishpatch.menu.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.MenuChanged;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.ZoneId;
import java.util.ArrayList;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Owners and managers organize menu categories against the real schema (KAN-87): positions stay
 * without gaps or duplicates, managers stay at their own locations (BR-007), only owners change the
 * shared menu, and every change raises the menu revision and publishes {@link MenuChanged}.
 */
@SpringBootTest
@Import({PostgresContainerConfiguration.class, MenuCategoriesIT.Events.class})
class MenuCategoriesIT {

  @Autowired private MenuCategories categories;
  @Autowired private LocationRepository locations;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private DataSource dataSource;
  @Autowired private Events events;

  private TwoTenants tenants;
  private StaffMember owner;

  @BeforeEach
  void setUp() {
    tenants =
        TwoTenants.create(tenantRepository, "menu-categories-%s".formatted(UUID.randomUUID()));
    owner = StaffMember.owner(UUID.randomUUID());
    events.received.clear();
  }

  @Test
  void create_appendsEachCategoryToItsOwnMenu() {
    UUID main = saveLocation(owner(), "main");

    MenuCategory drinks = as(() -> categories.create(owner, null, "Drinks", ""));
    MenuCategory sides = as(() -> categories.create(owner, null, " Sides ", " Small plates "));
    MenuCategory specials = as(() -> categories.create(owner, main, "Specials", ""));

    assertThat(drinks.getSortOrder()).contains(0);
    assertThat(sides.getSortOrder()).contains(1);
    assertThat(sides.getName()).isEqualTo("Sides");
    assertThat(sides.getDescription()).contains("Small plates");
    assertThat(specials.getSortOrder()).contains(0);
    assertThat(specials.getLocationId()).contains(main);
    assertThat(names(Optional.empty())).containsExactly("Drinks", "Sides");
    assertThat(names(Optional.of(main))).containsExactly("Specials");
  }

  @Test
  void concurrentCreates_onTheSameMenu_getTheirOwnPositions() throws Exception {
    CyclicBarrier start = new CyclicBarrier(2);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      List<Future<MenuCategory>> created = new ArrayList<>();
      for (String name : List.of("Drinks", "Sides")) {
        created.add(
            pool.submit(() -> {
              start.await(10, TimeUnit.SECONDS);
              return as(() -> categories.create(owner, null, name, ""));
            }));
      }
      Set<Integer> positions = new HashSet<>();
      for (Future<MenuCategory> category : created) {
        positions.add(category.get(30, TimeUnit.SECONDS).getSortOrder().orElseThrow());
      }

      assertThat(positions).containsExactlyInAnyOrder(0, 1);
      assertThat(revision(null)).isEqualTo(2);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void everyChange_raisesTheRevisionOfItsMenu_andPublishesTheChange() {
    UUID main = saveLocation(owner(), "main");

    MenuCategory brand = as(() -> categories.create(owner, null, "Drinks", ""));
    as(() -> categories.create(owner, main, "Specials", ""));
    as(() ->
        categories.update(
            owner,
            brand.getId(),
            ifMatch(brand),
            Optional.of("Cold drinks"),
            Optional.empty(),
            UnaryOperator.identity()));

    assertThat(revision(null)).isEqualTo(2);
    assertThat(revision(main)).isEqualTo(1);
    assertThat(events.received)
        .containsExactly(MenuChanged.at(null), MenuChanged.at(main), MenuChanged.at(null));
  }

  @Test
  void update_changesOnlyWhatIsSent_andAnEmptyDescriptionRemovesIt() {
    MenuCategory created = as(() -> categories.create(owner, null, "Drinks", "Cold and hot"));

    MenuCategory renamed =
        as(() ->
            categories.update(
                owner,
                created.getId(),
                ifMatch(created),
                Optional.of("Beverages"),
                Optional.empty(),
                UnaryOperator.identity()));
    MenuCategory cleared =
        as(() ->
            categories.update(
                owner,
                created.getId(),
                ifMatch(renamed),
                Optional.empty(),
                Optional.of(""),
                UnaryOperator.identity()));

    assertThat(renamed.getDescription()).contains("Cold and hot");
    assertThat(cleared.getName()).isEqualTo("Beverages");
    assertThat(cleared.getDescription()).isEmpty();
  }

  @Test
  void update_withAnOldVersion_isRefused() {
    MenuCategory created = as(() -> categories.create(owner, null, "Drinks", ""));
    as(() ->
        categories.update(
            owner,
            created.getId(),
            ifMatch(created),
            Optional.of("Beverages"),
            Optional.empty(),
            UnaryOperator.identity()));

    assertCode(
        () ->
            categories.update(
                owner,
                created.getId(),
                ifMatch(created),
                Optional.of("Soda"),
                Optional.empty(),
                UnaryOperator.identity()),
        PlatformErrorCode.PRECONDITION_FAILED);
  }

  @Test
  void archive_closesTheGap_andRestorePutsTheCategoryAtTheEnd() {
    MenuCategory drinks = as(() -> categories.create(owner, null, "Drinks", ""));
    as(() -> categories.create(owner, null, "Sides", ""));
    as(() -> categories.create(owner, null, "Desserts", ""));

    MenuCategory archived = as(() -> categories.archive(owner, drinks.getId(), ifMatch(drinks)));
    MenuCategory again = as(() -> categories.archive(owner, drinks.getId(), ifMatch(archived)));

    assertThat(archived.isArchived()).isTrue();
    assertThat(again.getVersion()).isEqualTo(archived.getVersion());
    assertThat(positions(Optional.empty())).containsExactly("Sides:0", "Desserts:1", "Drinks:-");

    MenuCategory restored = as(() -> categories.restore(owner, drinks.getId(), ifMatch(archived)));
    MenuCategory restoredAgain =
        as(() -> categories.restore(owner, drinks.getId(), ifMatch(restored)));

    assertThat(restoredAgain.getVersion()).isEqualTo(restored.getVersion());
    assertThat(positions(Optional.empty())).containsExactly("Sides:0", "Desserts:1", "Drinks:2");
  }

  @Test
  void reorder_appliesTheFullOrder_inOneTransaction() {
    UUID a = as(() -> categories.create(owner, null, "A", "")).getId();
    UUID b = as(() -> categories.create(owner, null, "B", "")).getId();
    UUID c = as(() -> categories.create(owner, null, "C", "")).getId();

    as(() -> {
      categories.reorder(owner, null, List.of(c, a, b));
      return null;
    });

    assertThat(positions(Optional.empty())).containsExactly("C:0", "A:1", "B:2");
  }

  @Test
  void reorder_missingRepeatedOrExtraCategory_isRefused() {
    UUID a = as(() -> categories.create(owner, null, "A", "")).getId();
    UUID b = as(() -> categories.create(owner, null, "B", "")).getId();

    for (List<UUID> wrong : List.of(List.of(a), List.of(a, a), List.of(a, b, UUID.randomUUID()))) {
      assertCode(
          () -> categories.reorder(owner, null, wrong), MenuErrorCode.CATEGORY_ORDER_MISMATCH);
    }
    assertThat(positions(Optional.empty())).containsExactly("A:0", "B:1");
  }

  @Test
  void manager_changesOnlyTheirOwnLocations_andReadsButNeverChangesTheSharedMenu() {
    UUID main = saveLocation(owner(), "main");
    UUID airport = saveLocation(owner(), "airport");
    StaffMember manager = StaffMember.at(UUID.randomUUID(), Set.of(main));
    final MenuCategory shared = as(() -> categories.create(owner, null, "Drinks", ""));
    final MenuCategory elsewhere = as(() -> categories.create(owner, airport, "Airport only", ""));

    MenuCategory own = as(() -> categories.create(manager, main, "Specials", ""));

    assertThat(own.getLocationId()).contains(main);
    assertThat(as(() -> categories.list(manager, Optional.empty()))).hasSize(1);
    assertCode(
        () -> categories.create(manager, null, "Mine", ""), LocationScopeErrorCode.OWNERS_ONLY);
    assertCode(
        () -> categories.create(manager, airport, "Mine", ""),
        LocationScopeErrorCode.LOCATION_NOT_ASSIGNED);
    assertCode(
        () -> categories.archive(manager, shared.getId(), ifMatch(shared)),
        LocationScopeErrorCode.OWNERS_ONLY);
    assertCode(
        () -> categories.archive(manager, elsewhere.getId(), ifMatch(elsewhere)),
        LocationScopeErrorCode.LOCATION_NOT_ASSIGNED);
    assertCode(
        () -> categories.reorder(manager, null, List.of(shared.getId())),
        LocationScopeErrorCode.OWNERS_ONLY);
    assertCode(
        () -> categories.list(manager, Optional.of(airport)),
        LocationScopeErrorCode.LOCATION_NOT_ASSIGNED);
  }

  @Test
  void unknownOrOtherTenantsLocationOrCategory_isNotFound() {
    UUID otherLocation = saveLocation(tenants.other(), "main");
    MenuCategory otherCategory =
        TwoTenants.as(tenants.other(), () -> categories.create(owner, otherLocation, "Theirs", ""));

    assertCode(
        () -> categories.create(owner, UUID.randomUUID(), "X", ""), PlatformErrorCode.NOT_FOUND);
    assertCode(() -> categories.create(owner, otherLocation, "X", ""), PlatformErrorCode.NOT_FOUND);
    assertCode(
        () -> categories.archive(owner, otherCategory.getId(), ifMatch(otherCategory)),
        PlatformErrorCode.NOT_FOUND);
  }

  private void assertCode(Runnable call, ErrorCode code) {
    assertThatThrownBy(() ->
            as(() -> {
              call.run();
              return null;
            }))
        .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  private List<String> names(Optional<UUID> location) {
    return as(() -> categories.list(owner, location)).stream().map(MenuCategory::getName).toList();
  }

  private List<String> positions(Optional<UUID> location) {
    List<String> out = new ArrayList<>();
    for (MenuCategory category : as(() -> categories.list(owner, location))) {
      out.add(
          "%s:%s"
              .formatted(
                  category.getName(), category.getSortOrder().map(String::valueOf).orElse("-")));
    }
    return out;
  }

  private long revision(UUID location) {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select revision from menu_revisions where tenant_id = ?
            and location_key = coalesce(?::uuid, '00000000-0000-0000-0000-000000000000')\
            """)
        .params(owner().getId(), location)
        .query(Long.class)
        .single();
  }

  private static IfMatch ifMatch(MenuCategory category) {
    return IfMatch.require(IfMatch.etag(category.getVersion()).formattedTag());
  }

  @Test
  void create_atTheCap_isRefused_andConcurrentCreatesCannotBothPass() throws Exception {
    for (int i = 0; i < MenuLimits.MAX_CATEGORIES - 1; i++) {
      int position = i;
      as(() -> categories.create(owner, null, "Category " + position, ""));
    }
    CyclicBarrier start = new CyclicBarrier(2);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      List<Future<String>> attempts = new ArrayList<>();
      for (String name : List.of("Last one", "One too many")) {
        attempts.add(
            pool.submit(() -> {
              start.await(10, TimeUnit.SECONDS);
              try {
                as(() -> categories.create(owner, null, name, ""));
                return "created";
              } catch (DomainException refused) {
                return refused.code().name();
              }
            }));
      }
      List<String> outcomes = new ArrayList<>();
      for (Future<String> attempt : attempts) {
        outcomes.add(attempt.get(30, TimeUnit.SECONDS));
      }
      assertThat(outcomes).containsExactlyInAnyOrder("created", "MENU_LIMIT_REACHED");
    } finally {
      pool.shutdownNow();
    }
    assertThat(names(Optional.empty())).hasSize(MenuLimits.MAX_CATEGORIES);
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
    return TwoTenants.as(owner(), work);
  }

  private Tenant owner() {
    return tenants.owner();
  }

  /** Collects the menu change events, in the order they were published. */
  @TestConfiguration(proxyBeanMethods = false)
  static class Events {

    final List<MenuChanged> received = new ArrayList<>();

    @EventListener
    void on(MenuChanged event) {
      received.add(event);
    }
  }
}

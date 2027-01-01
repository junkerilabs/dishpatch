package dev.manish.dishpatch.menu.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.github.benmanes.caffeine.cache.Cache;
import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.KitchenMark;
import dev.manish.dishpatch.menu.application.MenuItems.ItemDraft;
import dev.manish.dishpatch.menu.application.MenuItems.LocationSettings;
import dev.manish.dishpatch.menu.application.MenuModifiers.ChoiceDraft;
import dev.manish.dishpatch.menu.application.MenuModifiers.Limits;
import dev.manish.dishpatch.menu.application.PublicMenu.PublicCategory;
import dev.manish.dishpatch.menu.application.PublicMenu.PublicChoice;
import dev.manish.dishpatch.menu.application.PublicMenu.PublicItem;
import dev.manish.dishpatch.menu.application.PublicMenu.PublicModifierGroup;
import dev.manish.dishpatch.menu.application.PublicMenus.TaggedMenu;
import dev.manish.dishpatch.menu.domain.Availability;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.ModifierGroup;
import dev.manish.dishpatch.menu.infrastructure.MenuItemSearch;
import dev.manish.dishpatch.menu.infrastructure.MenuRevisions;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestLocations;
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
import java.util.function.UnaryOperator;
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
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The storefront's menu against the real schema (KAN-86): the location's prices and availability, a
 * fixed number of queries however large the menu, a cache that follows every change, search through
 * the full-text index, and 404 for an unknown or archived location (BR-002).
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class PublicMenusIT {

  /** Location check, revisions, and the five menu queries. */
  private static final int QUERIES_TO_BUILD = 7;

  /** Location check and revisions; the menu comes from the cache. */
  private static final int QUERIES_WHEN_CACHED = 2;

  @Autowired private PublicMenus menus;
  @Autowired private MenuCategories categories;
  @Autowired private MenuItems items;
  @Autowired private MenuModifiers modifiers;
  @Autowired private LocationRepository locations;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private CacheManager caches;
  @Autowired private DataSource dataSource;
  @Autowired private Locations activeLocations;
  @Autowired private MenuRevisions revisions;
  @Autowired private PublicMenuLoader loader;
  @Autowired private MenuItemSearch itemSearch;
  @Autowired private Clock clock;
  @Autowired private PlatformTransactionManager transactionManager;

  private final StatementCounter statements = new StatementCounter();
  private TwoTenants tenants;
  private StaffMember owner;
  private UUID main;
  private UUID uptown;

  @BeforeEach
  void setUp() {
    tenants = TwoTenants.create(tenantRepository, "public-menus-%s".formatted(UUID.randomUUID()));
    owner = StaffMember.owner(UUID.randomUUID());
    main = saveLocation("main");
    uptown = saveLocation("uptown");
    caches.getCache(PublicMenus.CACHE).clear();
    listeners().add(statements);
  }

  @AfterEach
  void stopCounting() {
    listeners().remove(statements);
  }

  @Test
  void read_showsTheLocationsMenu_withItsPricesAndAvailability() {
    MenuCategory mains = category(null, "Mains");
    MenuItem dal = item(mains, null, "Dal", "9.00");
    as(() ->
        items.setLocationSettings(
            owner, dal.getId(), main, new LocationSettings(new BigDecimal("9.50"), null, null)));
    MenuItem momo = item(mains, null, "Momo", "8.00");
    as(() ->
        items.setLocationSettings(
            owner, momo.getId(), main, new LocationSettings(null, Availability.HIDDEN, null)));
    MenuItem chai = item(mains, null, "Chai", "3.00");
    as(() -> items.setAvailability(owner, chai.getId(), anyVersion(), Availability.SOLD_OUT, null));
    MenuItem gone = item(mains, null, "Gone", "2.00");
    as(() -> items.archive(owner, gone.getId(), anyVersion()));
    item(category(main, "Main Street specials"), main, "Thali", "15.00");
    item(category(uptown, "Uptown specials"), uptown, "Burger", "12.00");
    MenuCategory retired = category(null, "Retired");
    item(retired, null, "Old dish", "1.00");
    as(() -> categories.archive(owner, retired.getId(), anyVersion()));

    PublicMenu menu = read(main).menu();

    assertThat(menu.locationId()).isEqualTo(main);
    assertThat(menu.categories())
        .extracting(PublicCategory::name)
        .containsExactly("Mains", "Main Street specials");
    assertThat(menu.categories().get(0).items())
        .extracting(PublicItem::name, PublicItem::price, PublicItem::available)
        .containsExactly(
            tuple("Dal", new BigDecimal("9.50"), true),
            tuple("Chai", new BigDecimal("3.00"), false));
    assertThat(read(uptown).menu().categories())
        .flatExtracting(PublicCategory::items)
        .extracting(PublicItem::name, PublicItem::price)
        .containsExactly(
            tuple("Dal", new BigDecimal("9.00")),
            tuple("Momo", new BigDecimal("8.00")),
            tuple("Chai", new BigDecimal("3.00")),
            tuple("Burger", new BigDecimal("12.00")));
  }

  @Test
  void read_offersModifierGroups_withTheLocationsChoiceAvailability() {
    MenuItem dal = item(category(null, "Mains"), null, "Dal", "9.00");
    ModifierGroup spice = spiceLevels();
    UUID hot = spice.getChoices().get(1).getId();
    as(() -> modifiers.offer(owner, dal.getId(), anyVersion(), List.of(spice.getId())));
    as(() -> modifiers.setChoiceAvailabilityAt(owner, spice.getId(), hot, main, false));

    PublicMenu menu = read(main).menu();

    assertThat(menu.categories().get(0).items().get(0).modifierGroupIds())
        .containsExactly(spice.getId());
    assertThat(menu.modifierGroups())
        .singleElement()
        .satisfies(group -> {
          assertThat(group.minChoices()).isEqualTo(1);
          assertThat(group.maxChoices()).isEqualTo(1);
          assertThat(group.choices())
              .extracting(PublicChoice::name, PublicChoice::available)
              .containsExactly(tuple("Mild", true), tuple("Hot", false));
        });
    assertThat(read(uptown).menu().modifierGroups().get(0).choices())
        .extracting(PublicChoice::available)
        .containsExactly(true, true);
  }

  @Test
  void read_listsOnlyTheModifierGroupsOfTheItemsItShows() {
    MenuCategory mains = category(null, "Mains");
    ModifierGroup spice = spiceLevels();
    ModifierGroup secret =
        as(() ->
            modifiers.create(
                owner,
                null,
                "Chef's trial",
                new Limits(0, 1),
                List.of(new ChoiceDraft("New sauce", null))));
    MenuItem dal = item(mains, null, "Dal", "9.00");
    MenuItem trial = item(mains, null, "Trial dish", "9.00");
    as(() -> modifiers.offer(owner, dal.getId(), anyVersion(), List.of(spice.getId())));
    as(() -> modifiers.offer(owner, trial.getId(), anyVersion(), List.of(secret.getId())));
    as(() ->
        items.setLocationSettings(
            owner, trial.getId(), main, new LocationSettings(null, Availability.HIDDEN, null)));

    assertThat(read(main).menu().modifierGroups())
        .extracting(PublicModifierGroup::id)
        .containsExactly(spice.getId());
    assertThat(read(uptown).menu().modifierGroups())
        .extracting(PublicModifierGroup::id)
        .containsExactlyInAnyOrder(spice.getId(), secret.getId());
  }

  @Test
  void read_runsTheSameNumberOfQueries_howeverLargeTheMenu() {
    MenuCategory mains = category(null, "Mains");
    ModifierGroup spice = spiceLevels();
    offeredWithSpice(mains, spice, "Dal");

    assertThat(queriesToRead()).isEqualTo(QUERIES_TO_BUILD);
    assertThat(queriesToRead()).isEqualTo(QUERIES_WHEN_CACHED);

    MenuCategory drinks = category(main, "Drinks");
    for (String name : List.of("Momo", "Thali", "Chow mein", "Sel roti")) {
      offeredWithSpice(mains, spice, name);
    }
    for (String name : List.of("Lassi", "Chai")) {
      offeredWithSpice(drinks, spiceLevels(), name);
    }

    assertThat(queriesToRead()).isEqualTo(QUERIES_TO_BUILD);
    assertThat(read(main).menu().categories()).flatExtracting(PublicCategory::items).hasSize(7);
    assertThat(queriesToRead()).isEqualTo(QUERIES_WHEN_CACHED);
  }

  @Test
  void everyMenuChange_changesTheTag_andTheMenu() {
    MenuItem dal = item(category(null, "Mains"), null, "Dal", "9.00");
    ModifierGroup spice = spiceLevels();
    UUID hot = spice.getChoices().get(1).getId();
    TaggedMenu first = read(main);

    assertThat(read(main).tag()).isEqualTo(first.tag());

    as(() -> modifiers.offer(owner, dal.getId(), anyVersion(), List.of(spice.getId())));
    TaggedMenu offered = read(main);
    as(() -> modifiers.setChoiceAvailabilityAt(owner, spice.getId(), hot, main, false));
    TaggedMenu hotGone = read(main);
    as(() ->
        items.setLocationSettings(
            owner, dal.getId(), main, new LocationSettings(new BigDecimal("10.00"), null, null)));
    TaggedMenu repriced = read(main);

    assertThat(List.of(first.tag(), offered.tag(), hotGone.tag(), repriced.tag()))
        .doesNotHaveDuplicates();
    assertThat(offered.menu().modifierGroups()).hasSize(1);
    assertThat(hotGone.menu().modifierGroups().get(0).choices().get(1).available()).isFalse();
    assertThat(repriced.menu().categories().get(0).items().get(0).price())
        .isEqualByComparingTo("10.00");
    // A brand-wide change reaches every location; a location's own change stays there.
    assertThat(read(uptown).menu().modifierGroups()).hasSize(1);
    assertThat(read(uptown).menu().categories().get(0).items().get(0).price())
        .isEqualByComparingTo("9.00");
  }

  @Test
  void committedChanges_dropTheCachedMenusTheyTouch() {
    final UUID dal = item(category(null, "Mains"), null, "Dal", "9.00").getId();
    read(main);
    read(uptown);
    assertThat(cachedMenus()).isEqualTo(2);

    as(() ->
        items.setLocationSettings(
            owner, dal, main, new LocationSettings(new BigDecimal("9.50"), null, null)));
    assertThat(cachedMenus()).isOne();

    read(main);
    as(() -> items.setAvailability(owner, dal, anyVersion(), Availability.SOLD_OUT, null));
    assertThat(cachedMenus()).isZero();
  }

  @Test
  void aChangeMadeThroughOneInstance_isServedByAnother() {
    final UUID dal = item(category(null, "Mains"), null, "Dal", "9.50").getId();
    // A second instance with its own cache hears no events from this one, as on another server.
    CacheManager otherCaches = new CaffeineCacheManager(PublicMenus.CACHE);
    PublicMenus otherServer =
        new PublicMenus(activeLocations, revisions, loader, itemSearch, otherCaches, clock);
    assertThat(firstItem(otherServer).price()).isEqualByComparingTo("9.50");
    assertThat(cachedMenus(otherCaches)).isOne();

    as(() ->
        items.update(
            owner,
            dal,
            anyVersion(),
            new MenuItems.ItemChanges(
                Optional.empty(),
                Optional.empty(),
                Optional.of(new BigDecimal("12.25")),
                Optional.empty(),
                Optional.empty(),
                UnaryOperator.identity())));

    assertThat(cachedMenus(otherCaches)).isOne();
    assertThat(firstItem(otherServer).price()).isEqualByComparingTo("12.25");
    assertThat(firstItem(menus).price()).isEqualByComparingTo("12.25");
  }

  @Test
  void read_unknownOrArchivedLocation_isNotFound_butAnEmptyMenuIsFound() {
    assertThat(read(main).menu().categories()).isEmpty();

    TestLocations.archive(JdbcClient.create(dataSource), uptown);
    for (UUID missing : List.of(uptown, UUID.randomUUID())) {
      assertThatThrownBy(() -> read(missing))
          .isInstanceOfSatisfying(
              DomainException.class,
              e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
    }
  }

  @Test
  void read_otherTenantsLocation_isNotFound() {
    item(category(null, "Mains"), null, "Dal", "9.00");

    assertThatThrownBy(() -> TwoTenants.as(tenants.other(), () -> menus.read(main)))
        .isInstanceOf(DomainException.class);
  }

  @Test
  void search_findsShownItemsByTheStartOfWordsInNamesAndTags() {
    MenuCategory mains = category(null, "Mains");
    MenuItem tikka = item(mains, null, "Chicken Tikka Masala", "14.00");
    as(() ->
        items.update(
            owner,
            tikka.getId(),
            anyVersion(),
            new MenuItems.ItemChanges(
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.of(List.of("Gluten Free", "spicy")),
                Optional.empty(),
                UnaryOperator.identity())));
    MenuItem chow = item(mains, null, "Chicken Chow Mein", "12.00");
    as(() ->
        items.setLocationSettings(
            owner, chow.getId(), main, new LocationSettings(null, Availability.HIDDEN, null)));
    item(category(uptown, "Uptown"), uptown, "Chicken Burger", "11.00");
    item(mains, null, "Dal", "9.00");

    assertThat(search(main, "chick"))
        .extracting(PublicItem::name)
        .containsExactly("Chicken Tikka Masala");
    assertThat(search(main, "GLUTEN tik"))
        .extracting(PublicItem::name)
        .containsExactly("Chicken Tikka Masala");
    assertThat(search(uptown, "chicken"))
        .extracting(PublicItem::name)
        .containsExactlyInAnyOrder("Chicken Tikka Masala", "Chicken Chow Mein", "Chicken Burger");
    assertThat(search(main, "!!! ' &")).isEmpty();
    assertThat(search(main, "pizza")).isEmpty();
  }

  private int queriesToRead() {
    statements.start();
    read(main);
    return statements.stop();
  }

  private int cachedMenus() {
    return cachedMenus(caches);
  }

  private static int cachedMenus(CacheManager manager) {
    return ((Cache<?, ?>) manager.getCache(PublicMenus.CACHE).getNativeCache()).asMap().size();
  }

  /** The first item of the main location's menu, read in a transaction as the service's own are. */
  private PublicItem firstItem(PublicMenus server) {
    TransactionTemplate read = new TransactionTemplate(transactionManager);
    read.setReadOnly(true);
    read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    return as(() ->
        read.execute(
            status -> server.read(main).menu().categories().getFirst().items().getFirst()));
  }

  private TaggedMenu read(UUID locationId) {
    return as(() -> menus.read(locationId));
  }

  private List<PublicItem> search(UUID locationId, String text) {
    return as(() -> menus.search(locationId, text));
  }

  private void offeredWithSpice(MenuCategory category, ModifierGroup spice, String name) {
    MenuItem item = item(category, category.getLocationId().orElse(null), name, "10.00");
    as(() -> modifiers.offer(owner, item.getId(), anyVersion(), List.of(spice.getId())));
  }

  private ModifierGroup spiceLevels() {
    return as(() ->
        modifiers.create(
            owner,
            null,
            "Spice",
            new Limits(1, 1),
            List.of(new ChoiceDraft("Mild", null), new ChoiceDraft("Hot", BigDecimal.ONE))));
  }

  private MenuCategory category(UUID locationId, String name) {
    return as(() -> categories.create(owner, locationId, name, ""));
  }

  private MenuItem item(MenuCategory category, UUID locationId, String name, String price) {
    return as(() ->
        items.create(
            owner,
            new ItemDraft(
                category.getId(),
                locationId,
                name,
                "",
                new BigDecimal(price),
                List.of(),
                null,
                KitchenMark.NONE)));
  }

  private static IfMatch anyVersion() {
    return IfMatch.require("*");
  }

  private UUID saveLocation(String slug) {
    return as(() ->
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

  private List<QueryExecutionListener> listeners() {
    ProxyDataSource proxy = (ProxyDataSource) dataSource;
    return ((ChainListener) proxy.getProxyConfig().getQueryListener()).getListeners();
  }

  /**
   * Counts the statements the test's own thread sends, from {@code JdbcClient} and JPA alike, since
   * every statement goes through the data source proxy.
   */
  private static final class StatementCounter implements QueryExecutionListener {

    private final AtomicInteger count = new AtomicInteger();
    private volatile Thread counting;

    void start() {
      count.set(0);
      counting = Thread.currentThread();
    }

    int stop() {
      counting = null;
      return count.get();
    }

    @Override
    public void beforeQuery(ExecutionInfo execution, List<QueryInfo> queries) {
      // Counted once the statement has run.
    }

    @Override
    public void afterQuery(ExecutionInfo execution, List<QueryInfo> queries) {
      if (Thread.currentThread() == counting) {
        count.incrementAndGet();
      }
    }
  }
}

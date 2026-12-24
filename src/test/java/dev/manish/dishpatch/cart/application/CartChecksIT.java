package dev.manish.dishpatch.cart.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.cart.CartChecks;
import dev.manish.dishpatch.cart.CartErrorCode;
import dev.manish.dishpatch.cart.CheckedCart;
import dev.manish.dishpatch.location.application.DeliveryZones;
import dev.manish.dishpatch.location.domain.DeliveryZone;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.ModifierChoice;
import dev.manish.dishpatch.menu.domain.ModifierGroup;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The cart checks against the real schema (KAN-95): a cart of any size takes the same statements,
 * and each rejection reason the database decides, such as another restaurant's or another
 * location's item, is refused with its code.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class CartChecksIT {

  @Autowired private CartChecks carts;
  @Autowired private DeliveryZones zones;
  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;

  private TwoTenants tenants;
  private UUID locationId;
  private UUID otherLocationId;
  private UUID curry;
  private UUID hot;
  private UUID lassi;
  private UUID archived;
  private UUID otherLocationsItem;
  private UUID otherRestaurantsItem;

  @BeforeEach
  void createLocationsAndMenu() {
    tenants =
        TwoTenants.create(
            tenantRepository, "cart-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
    inOwner(() -> {
      Location main =
          locations.save(
              CartFixtures.openAllWeek("main", CartFixtures.rules(BigDecimal.ZERO, null, null)));
      Location other =
          locations.save(
              CartFixtures.openAllWeek("other", CartFixtures.rules(BigDecimal.ZERO, null, null)));
      locationId = main.getId();
      otherLocationId = other.getId();
      ModifierGroup spice = ModifierGroup.brandWide("Spice");
      spice.addChoice("Mild", BigDecimal.ZERO);
      ModifierChoice hotChoice = spice.addChoice("Hot", BigDecimal.ONE);
      spice.limitChoices(1, 1);
      UUID spiceId = groups.save(spice).getId();
      hot = hotChoice.getId();
      UUID mains = categories.save(MenuCategory.brandWide("Mains", "", 0)).getId();
      MenuItem curryItem = MenuItem.brandWide(mains, "Curry", "", new BigDecimal("9.50"), 0);
      curryItem.offerModifierGroups(List.of(spiceId));
      curry = items.save(curryItem).getId();
      lassi = items.save(MenuItem.brandWide(mains, "Lassi", "", new BigDecimal("4.00"), 1)).getId();
      MenuItem gone = MenuItem.brandWide(mains, "Gone", "", BigDecimal.ONE, 2);
      gone.archive(Instant.now());
      archived = items.save(gone).getId();
      UUID theirCategory =
          categories.save(MenuCategory.forLocation(otherLocationId, "Specials", "", 0)).getId();
      otherLocationsItem =
          items
              .save(
                  MenuItem.forLocation(
                      theirCategory, otherLocationId, "Special", "", BigDecimal.TEN, 0))
              .getId();
      zones.create(
          locationId,
          DeliveryZone.Shape.area(CartFixtures.ZONE),
          new DeliveryZone.Terms("Downtown", new BigDecimal("2.50"), null));
      return null;
    });
    otherRestaurantsItem =
        TwoTenants.as(
            tenants.other(),
            () ->
                transaction.execute(status -> {
                  UUID theirs = categories.save(MenuCategory.brandWide("Theirs", "", 0)).getId();
                  return items
                      .save(MenuItem.brandWide(theirs, "Theirs", "", BigDecimal.ONE, 0))
                      .getId();
                }));
  }

  @AfterEach
  void removeTenants() {
    JdbcClient jdbc = JdbcClient.create(dataSource);
    List<UUID> ids = List.of(tenants.owner().getId(), tenants.other().getId());
    for (String table : CartFixtures.TABLES) {
      jdbc.sql("delete from %s where tenant_id in (:ids)".formatted(table))
          .param("ids", ids)
          .update();
    }
    // The tenants stay: the audit log the location changes wrote is append-only.
  }

  @Test
  void cartsOfAnySize_takeTheSameNumberOfStatements() {
    Cart small = pickup(new Cart.Line(curry, 1, List.of(hot), ""));
    List<Cart.Line> many = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      many.add(
          new Cart.Line(i % 2 == 0 ? curry : lassi, 2, i % 2 == 0 ? List.of(hot) : List.of(), ""));
    }
    Cart large = new Cart(locationId, Fulfillment.PICKUP, null, many, null, false);
    inOwner(() -> carts.check(small));

    int forSmall = statements(() -> carts.check(small));
    AtomicInteger lines = new AtomicInteger();
    int forLarge = statements(() -> lines.set(carts.check(large).lines().size()));

    assertThat(lines).hasValue(20);
    assertThat(forLarge).isEqualTo(forSmall);
  }

  @Test
  void goodDeliveryCart_isPriced_withTheZonesFee() {
    CheckedCart cart =
        inOwner(() ->
            carts.check(
                new Cart(
                    locationId,
                    Fulfillment.DELIVERY,
                    new Cart.Delivery(
                        null, CartFixtures.INSIDE.latitude(), CartFixtures.INSIDE.longitude()),
                    List.of(new Cart.Line(curry, 2, List.of(hot), "Extra hot")),
                    null,
                    false)));

    assertThat(cart.subtotal()).isEqualTo(Money.of("21.00", "USD"));
    assertThat(cart.deliveryFee()).isEqualTo(Money.of("2.50", "USD"));
    assertThat(cart.lines().getFirst().choices().getFirst().choiceName()).isEqualTo("Hot");
  }

  @Test
  void deliveryOutsideTheZones_isRefused() {
    assertRefused(
        new Cart(
            locationId,
            Fulfillment.DELIVERY,
            new Cart.Delivery(
                null, CartFixtures.OUTSIDE.latitude(), CartFixtures.OUTSIDE.longitude()),
            List.of(new Cart.Line(lassi, 1, List.of(), "")),
            null,
            false),
        CartErrorCode.OUTSIDE_DELIVERY_ZONES);
  }

  @Test
  void archivedItems_otherLocationsItems_andOtherRestaurantsItems_areNotOnTheMenu() {
    for (UUID item : List.of(archived, otherLocationsItem, otherRestaurantsItem)) {
      assertRefused(pickup(new Cart.Line(item, 1, List.of(), "")), CartErrorCode.ITEM_NOT_ON_MENU);
    }
  }

  @Test
  void requiredChoiceLeftOut_isRefused() {
    assertRefused(
        pickup(new Cart.Line(curry, 1, List.of(), "")), CartErrorCode.CHOICE_COUNT_INVALID);
  }

  @Test
  void pausedLocation_isRefused() {
    inOwner(() -> {
      Location main = locations.findById(locationId).orElseThrow();
      main.acceptOrders(false);
      return locations.save(main);
    });

    assertRefused(pickup(new Cart.Line(lassi, 1, List.of(), "")), CartErrorCode.LOCATION_CLOSED);
  }

  private void assertRefused(Cart cart, CartErrorCode code) {
    assertThatThrownBy(() -> inOwner(() -> carts.check(cart)))
        .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  private Cart pickup(Cart.Line line) {
    return new Cart(locationId, Fulfillment.PICKUP, null, List.of(line), null, false);
  }

  private int statements(Runnable check) {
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
    chain.addListener(counter);
    try {
      inOwner(() -> {
        check.run();
        return null;
      });
    } finally {
      chain.getListeners().remove(counter);
    }
    return count.get();
  }

  private <T> T inOwner(Supplier<T> work) {
    return TwoTenants.as(tenants.owner(), () -> transaction.execute(status -> work.get()));
  }
}
